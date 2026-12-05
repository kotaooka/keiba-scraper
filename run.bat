@echo off
set "KEIBA_CWD=%CD%"
cd /d "%~dp0"
chcp 65001 > nul

if not exist venv\Scripts\python.exe (
    echo Virtual environment not found. Run setup.bat first.
    pause
    exit /b 1
)

venv\Scripts\python.exe keiba_scraper.py %*
pause
