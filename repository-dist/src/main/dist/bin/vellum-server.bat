@echo off
rem Vellum standalone server launcher (Windows).
rem
rem Runs com.humanfactor.emf.repository.launch.ServerLauncher against every jar in ..\lib. This distribution ships the
rem embedded Jetty jars, so the default vellum.http.provider=auto resolves to Jetty. Force a host with
rem VELLUM_HTTP_PROVIDER=jetty^|jdk. Configure everything else through VELLUM_* environment variables
rem (see docs\config-reference.md). Extra JVM flags go in JAVA_OPTS.
setlocal
set "DIR=%~dp0.."
java %JAVA_OPTS% -cp "%DIR%\lib\*" com.humanfactor.emf.repository.launch.ServerLauncher %*
