/** Java @NotBlank / @Size on String: UTF-16 units and Character.isWhitespace. */
export function validResetPassword(value: string): boolean {
  return value.length >= 12 && value.length <= 128
    && /[^\u0009-\u000D\u001C-\u0020\u1680\u2000-\u2006\u2008-\u200A\u2028\u2029\u205F\u3000]/u.test(value);
}
