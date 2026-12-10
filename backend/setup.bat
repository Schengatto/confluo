@echo off
setlocal
cd /d "%~dp0"

rem Nei blocchi tra parentesi "exit /b" senza codice restituisce l'errorlevel di Python:
rem la variabile errorlevel verrebbe espansa prima di eseguire il blocco, quindi a 0.

where py >nul 2>nul
if %errorlevel%==0 (
    py -3 "%~dp0confluo_setup.py" %*
    exit /b
)

where python3 >nul 2>nul
if %errorlevel%==0 (
    python3 "%~dp0confluo_setup.py" %*
    exit /b
)

where python >nul 2>nul
if %errorlevel%==0 (
    python "%~dp0confluo_setup.py" %*
    exit /b
)

rem Niente fallback "Python dentro un container" come in setup.sh: docker compose
rem lanciato in un container Linux non vede i percorsi Windows dell'host, quindi i
rem bind mount relativi (./data/...) finirebbero in cartelle sbagliate sul demone.
echo Errore: Python 3 non trovato.
echo Installa Python 3 da https://www.python.org/downloads/ (oppure: winget install Python.Python.3.12),
echo poi riapri il terminale e rilancia setup.bat. Serve anche Docker Desktop avviato.
exit /b 1
