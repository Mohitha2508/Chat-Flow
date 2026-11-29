@echo off
rem UI preview WITHOUT MySQL: runs Chat Flow on an in-memory H2 database on port 8081 (data is lost on exit).
rem For development/demo only. The real application uses MySQL: "mvnw.cmd spring-boot:run".
rem Optional: set PREVIEW_ADMIN_PASSWORD (10+ chars) first to get a throwaway "previewadmin" account.
set "CF_BACKEND=%~dp0"
echo Chat Flow backend: %CF_BACKEND%
cd /d "%CF_BACKEND%"
set "CF_ADMIN_ARGS="
if defined PREVIEW_ADMIN_PASSWORD set "CF_ADMIN_ARGS=--chatflow.admin.username=previewadmin --chatflow.admin.password=%PREVIEW_ADMIN_PASSWORD%"
call "%CF_BACKEND%mvnw.cmd" -q spring-boot:run -Dspring-boot.run.useTestClasspath=true -Dspring-boot.run.profiles=test "-Dspring-boot.run.arguments=--spring.config.additional-location=file:./src/test/resources/application-test.properties --server.port=8081 --chatflow.websocket.allowed-origins=http://localhost:8081 --chatflow.storage.location=./data/preview-uploads %CF_ADMIN_ARGS%"
