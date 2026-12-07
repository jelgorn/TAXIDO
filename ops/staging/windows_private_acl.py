"""Inspect a Windows file handle's owner and DACL using stable SIDs."""
import ctypes as ct
from ctypes import wintypes as w
import msvcrt
from pathlib import Path

from private_config import PrivateFileError


kernel = ct.WinDLL("kernel32", use_last_error=True)
security = ct.WinDLL("advapi32", use_last_error=True)
pointer = ct.c_void_p


def api(library, name, result, *arguments):
    function = getattr(library, name)
    function.restype = result
    function.argtypes = arguments
    return function


def require_inspection(condition):
    if not condition:
        raise PrivateFileError("NOT_VERIFIED")


current_process = api(kernel, "GetCurrentProcess", w.HANDLE)
current_thread = api(kernel, "GetCurrentThread", w.HANDLE)
close_handle = api(kernel, "CloseHandle", w.BOOL, w.HANDLE)
local_free = api(kernel, "LocalFree", pointer, pointer)
final_path = api(kernel, "GetFinalPathNameByHandleW", w.DWORD, w.HANDLE, w.LPWSTR, w.DWORD, w.DWORD)
open_process_token = api(security, "OpenProcessToken", w.BOOL, w.HANDLE, w.DWORD, ct.POINTER(w.HANDLE))
open_thread_token = api(security, "OpenThreadToken", w.BOOL, w.HANDLE, w.DWORD, w.BOOL, ct.POINTER(w.HANDLE))
token_information = api(security, "GetTokenInformation", w.BOOL, w.HANDLE, w.DWORD, pointer, w.DWORD, ct.POINTER(w.DWORD))
get_security_info = api(security, "GetSecurityInfo", w.DWORD, w.HANDLE, w.DWORD, w.DWORD,
                        ct.POINTER(pointer), pointer, ct.POINTER(pointer), pointer, ct.POINTER(pointer))
get_ace = api(security, "GetAce", w.BOOL, pointer, w.DWORD, ct.POINTER(pointer))
convert_sid = api(security, "ConvertSidToStringSidW", w.BOOL, pointer, ct.POINTER(w.LPWSTR))

TRUSTED_SYSTEM = {"S-1-5-18", "S-1-5-32-544"}  # LocalSystem, built-in Administrators
TOKEN_QUERY = 0x0008
TOKEN_USER = 1
ERROR_NO_TOKEN = 1008
FILE_OBJECT = 1
OWNER_AND_DACL = 0x0005
ALLOW_ACE, DENY_ACE = 0, 1


class AclHeader(ct.Structure):
    _fields_ = [("revision", w.BYTE), ("reserved", w.BYTE), ("size", w.WORD),
                ("count", w.WORD), ("reserved2", w.WORD)]


class AceHeader(ct.Structure):
    _fields_ = [("kind", w.BYTE), ("flags", w.BYTE), ("size", w.WORD), ("mask", w.DWORD)]


def sid_string(sid):
    result = w.LPWSTR()
    require_inspection(convert_sid(sid, ct.byref(result)))
    try:
        return result.value
    finally:
        local_free(result)


def effective_user():
    token = w.HANDLE()
    if not open_thread_token(current_thread(), TOKEN_QUERY, True, ct.byref(token)):
        require_inspection(ct.get_last_error() == ERROR_NO_TOKEN)
        require_inspection(open_process_token(current_process(), TOKEN_QUERY, ct.byref(token)))
    try:
        size = w.DWORD()
        token_information(token, TOKEN_USER, None, 0, ct.byref(size))
        require_inspection(0 < size.value <= 4096)
        value = ct.create_string_buffer(size.value)
        require_inspection(token_information(token, TOKEN_USER, value, size, ct.byref(size)))
        return sid_string(pointer.from_buffer(value))
    finally:
        close_handle(token)


def verify_acl(fd, path):
    handle = msvcrt.get_osfhandle(fd)
    resolved = ct.create_unicode_buffer(32768)
    length = final_path(handle, resolved, len(resolved), 0)
    require_inspection(0 < length < len(resolved))
    actual = resolved.value
    require_inspection(actual.startswith("\\\\?\\") and Path(actual[4:]) == path)
    trusted = TRUSTED_SYSTEM | {effective_user()}
    owner, dacl, descriptor = pointer(), pointer(), pointer()
    # Opening this descriptor for reading already requires the effective token's read access.
    require_inspection(get_security_info(handle, FILE_OBJECT, OWNER_AND_DACL,
                                         ct.byref(owner), None, ct.byref(dacl), None, ct.byref(descriptor)) == 0)
    try:
        require_inspection(owner.value)
        if not dacl.value or sid_string(owner) not in trusted:
            raise PrivateFileError("BLOCKED")
        for index in range(AclHeader.from_address(dacl.value).count):
            ace = pointer()
            require_inspection(get_ace(dacl, index, ct.byref(ace)))
            header = AceHeader.from_address(ace.value)
            require_inspection(header.kind in {ALLOW_ACE, DENY_ACE} and header.size >= 16)
            # Inspect inherited allow ACEs too. Deny ACEs can only narrow access.
            if header.kind == ALLOW_ACE and header.mask and sid_string(ace.value + ct.sizeof(AceHeader)) not in trusted:
                raise PrivateFileError("BLOCKED")
    finally:
        local_free(descriptor)
