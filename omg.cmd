@echo off
set "OMG_ROOT=%~dp0"
set "PYTHONPATH=%OMG_ROOT%;%PYTHONPATH%"
python -m omg %*
