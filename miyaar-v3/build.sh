#!/usr/bin/env bash
set -o errexit
python -m pip install -r requirements-render.txt
python manage.py collectstatic --noinput
python manage.py migrate --noinput
python manage.py bootstrap_developer

python manage.py bootstrap_hospital_manager
