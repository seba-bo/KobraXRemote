@echo off
setlocal
pushd "%~dp0"

if defined JAVA_HOME goto validate_java
set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
call :check_java
if not errorlevel 1 goto java_ready
set "JAVA_HOME=C:\Program Files\JetBrains\PyCharm 2025.2.0.1\jbr"
call :check_java
if not errorlevel 1 goto java_ready
goto java_error

:validate_java
call :check_java
if errorlevel 1 goto java_error

:java_ready

if not exist "local.properties" (
    if exist "android\local.properties" (
        copy /Y "android\local.properties" "local.properties" >nul
        if errorlevel 1 (
            echo ERROR: Could not create local.properties from android\local.properties.
            popd
            exit /b 1
        )
    ) else (
        echo ERROR: local.properties is missing and android\local.properties was not found.
        echo Create local.properties in the project root with the Android SDK path, for example:
        echo sdk.dir=C:\\Users\\your-name\\AppData\\Local\\Android\\sdk
        popd
        exit /b 1
    )
)

set "PATH=%JAVA_HOME%\bin;%PATH%"
set "BUILD_VARIANT=debug"
set "BUILD_ACTION=build"
if "%~1"=="" goto select_task
if /I "%~1"=="install" goto install_action
if /I "%~1"=="debug" goto variant_action
if /I "%~1"=="release" goto variant_action
goto usage

:variant_action
set "BUILD_VARIANT=%~1"
if "%~2"=="" goto select_task
if /I "%~2"=="install" goto set_install
goto usage

:set_install
set "BUILD_ACTION=install"
if not "%~3"=="" goto usage
goto select_task

:install_action
set "BUILD_ACTION=install"
if "%~2"=="" goto select_task
if /I "%~2"=="debug" goto select_task
if /I "%~2"=="release" goto install_release
goto usage

:install_release
set "BUILD_VARIANT=release"
if not "%~3"=="" goto usage
goto select_task

:usage
echo Usage: build-apk.bat [debug^|release] [install]
echo        build-apk.bat install [debug^|release]
popd
exit /b 2

:select_task
if /I "%BUILD_ACTION%"=="install" goto install_task
set "GRADLE_TASK=assembleDebug"
if /I "%BUILD_VARIANT%"=="release" set "GRADLE_TASK=assembleRelease"
goto run_task

:install_task
set "GRADLE_TASK=installDebug"
if /I "%BUILD_VARIANT%"=="release" set "GRADLE_TASK=installRelease"

:run_task
call "android\gradlew.bat" %GRADLE_TASK%
set "BUILD_RESULT=%ERRORLEVEL%"
if not "%BUILD_RESULT%"=="0" goto done
if /I "%BUILD_ACTION%"=="install" goto installed
if /I "%BUILD_VARIANT%"=="release" goto release_output
echo APK: app\build\outputs\apk\debug\app-debug.apk
goto done

:release_output
echo APK: app\build\outputs\apk\release\app-release.apk
goto done

:installed
echo Installed %BUILD_VARIANT% build on the connected device.

:done
popd
exit /b %BUILD_RESULT%

:java_error
echo ERROR: A working Java JDK was not found.
echo Install JDK 17 or 21, or set JAVA_HOME to its installation folder.
popd
exit /b 1

:check_java
if not exist "%JAVA_HOME%\bin\java.exe" exit /b 1
"%JAVA_HOME%\bin\java.exe" -version >nul 2>&1
exit /b %ERRORLEVEL%
