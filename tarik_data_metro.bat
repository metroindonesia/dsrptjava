@echo off
setlocal
title Tarik Data Metro (Java)

cd /d "%~dp0"

set "JAR=%IFX_JDBC_JAR%"
if "%JAR%"=="" set "JAR=ifxjdbc.jar"

if not exist "%JAR%" (
  echo ERROR: Driver JDBC Informix ^(%JAR%^) tidak ditemukan di %~dp0
  echo Letakkan ifxjdbc.jar di folder ini atau set env IFX_JDBC_JAR=C:\path\to\ifxjdbc.jar
  pause
  exit /b 1
)

echo Menarik data sales dari database Informix via JDBC...
echo.
java -cp ".;%JAR%" PullMetroSales.java %*
if errorlevel 1 (
  echo.
  echo GAGAL - cek koneksi ke server database atau konfigurasi ifx_config.properties. Detail ada di pull_log.txt
  pause
  exit /b 1
)

echo.
echo Selesai. Membuka dashboard...
if exist "%~dp0metro-dsr-viewer.html" (
  start "" "%~dp0metro-dsr-viewer.html"
)
timeout /t 3 >nul
