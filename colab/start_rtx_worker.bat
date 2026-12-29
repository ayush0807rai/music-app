@echo off
setlocal
cd /d "%~dp0"

set "VENV_DIR=%~dp0.venv_rtx"
set "VENV_PY=%VENV_DIR%\Scripts\python.exe"
set "READY_FLAG=%VENV_DIR%\.deps_ready"

set "SYS_PY=%LocalAppData%\Programs\Python\Python314\python.exe"
if not exist "%SYS_PY%" (
    for /f "delims=" %%P in ('where py 2^>nul') do (
        set "SYS_PY=py -3"
        goto :found_py
    )
    set "SYS_PY=python"
)
:found_py

if not exist "%VENV_PY%" (
    echo [1/3] Creating Python virtual environment in .venv_rtx...
    %SYS_PY% -m venv "%VENV_DIR%"
    if errorlevel 1 (
        echo Failed to create virtual environment.
        pause
        exit /b 1
    )
)

if not exist "%READY_FLAG%" (
    echo [2/3] Installing PyTorch CUDA 12.8 for RTX 2050 + Demucs + Supabase...
    echo       ^(First-time setup downloads ~2.5 GB; future runs start in 1 second.^)
    "%VENV_PY%" -m pip install --upgrade pip
    "%VENV_PY%" -m pip install torch torchaudio --index-url https://download.pytorch.org/whl/cu128
    if errorlevel 1 (
        echo Failed installing PyTorch CUDA.
        pause
        exit /b 1
    )
    "%VENV_PY%" -m pip install demucs requests supabase imageio-ffmpeg numpy
    if errorlevel 1 (
        echo Failed installing Demucs/Supabase dependencies.
        pause
        exit /b 1
    )
    echo ready > "%READY_FLAG%"
)

echo [3/3] Launching Euphony Local RTX Stem Worker...
"%VENV_PY%" "%~dp0local_rtx_worker.py"
if errorlevel 1 (
    echo.
    echo Worker exited with an error.
    pause
)
