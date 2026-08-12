@echo off
setlocal
cd /d "%~dp0.."

echo [1/5] Checking port 8081...
for /f "tokens=5" %%P in ('netstat -ano ^| findstr LISTENING ^| findstr :8081') do (
  echo Stopping PID %%P on port 8081
  taskkill /PID %%P /F >nul 2>&1
)

echo [2/5] Resetting ADB reverse...
adb reverse --remove-all
adb reverse tcp:8081 tcp:8081
adb reverse --list

echo [3/5] Building and installing debug APK...
call android\gradlew.bat clean assembleDebug
if errorlevel 1 exit /b 1
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
if errorlevel 1 exit /b 1

echo [4/5] Starting Metro...
start "LocalMusic Metro" cmd /k "cd /d %CD% && npx react-native start --reset-cache"

timeout /t 3 /nobreak >nul

echo [5/5] Launching LocalMusic...
adb shell am force-stop com.localmusic
adb shell monkey -p com.localmusic 1

echo.
echo LocalMusic debug launch sequence complete.
echo Keep the Metro window open while running the debug APK.
