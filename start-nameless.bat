@echo off
setlocal
set JAVA_CMD=java
set SERVER_JAR=

if exist "paper-server\build\libs\paper-paperclip-*.jar" (
    for %%F in (paper-server\build\libs\paper-paperclip-*.jar) do set SERVER_JAR=%%~fF
)

if not defined SERVER_JAR if exist "paper-server\build\libs\paper-server-*.jar" (
    for %%F in (paper-server\build\libs\paper-server-*.jar) do set SERVER_JAR=%%~fF
)

if not defined SERVER_JAR (
    echo No built server jar was found in paper-server\build\libs.
    echo Build it first with: .\gradlew.bat :paper-server:jar
    exit /b 1
)

echo Starting Nameless from %SERVER_JAR%
echo Recommended settings: 6G initial, 8G max heap on this system.
"%JAVA_CMD%" -Xms6G -Xmx8G -XX:+UseG1GC -XX:MaxGCPauseMillis=200 -XX:+ParallelRefProcEnabled -XX:+UseStringDeduplication -jar "%SERVER_JAR%" --nogui
endlocal
