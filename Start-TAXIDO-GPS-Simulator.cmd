@echo off
setlocal
cd /d "%~dp0"
where py >nul 2>nul
if errorlevel 1 (
  python -B mobile\driver-android\scripts\gps_simulator.py %*
) else (
  py -3 -B mobile\driver-android\scripts\gps_simulator.py %*
)
if errorlevel 1 (
  echo Simulator failed. Requires Python 3 with tkinter and Android SDK.
  pause
)
