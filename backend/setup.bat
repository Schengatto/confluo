@echo off
setlocal
cd /d "%~dp0"

where py >nul 2>nul
if %errorlevel%==0 (
    py -3 "%~dp0confluo_setup.py" %*
    exit /b %errorlevel%
)

where python3 >nul 2>nul
if %errorlevel%==0 (
    python3 "%~dp0confluo_setup.py" %*
    exit /b %errorlevel%
)

where python >nul 2>nul
if %errorlevel%==0 (
    python "%~dp0confluo_setup.py" %*
    exit /b %errorlevel%
)

where docker >nul 2>nul
if %errorlevel% neq 0 (
    echo Errore: installa Docker Desktop prima di continuare.
    exit /b 1
)

docker run --rm -it -v "%CD%:/work" -w /work -v /var/run/docker.sock:/var/run/docker.sock docker:cli sh -c "apk add --no-cache python3 >/dev/null && python3 confluo_setup.py %*"
exit /b %errorlevel%
