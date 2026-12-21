@echo off
setlocal
pushd "%~dp0" || exit /b 1
if not exist ".\signal-server.exe" goto incomplete
if not defined WEB_DIST_DIR if not exist ".\web\index.html" goto incomplete

echo Mohe Transfer - Keep this window open. Press Ctrl+C to stop.
if not defined SIGNAL_ADDR if not defined TLS_CERT_FILE echo Local check: http://127.0.0.1:8080/health
".\signal-server.exe"
set "result=%ERRORLEVEL%"
popd
if not "%result%"=="0" pause
exit /b %result%

:incomplete
echo Missing signal-server.exe or web\index.html. Extract the entire ZIP first.
popd
pause
exit /b 1
