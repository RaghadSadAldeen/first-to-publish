import os

from django.contrib.auth.models import Group, User
from django.contrib.auth.password_validation import validate_password
from django.core.exceptions import ValidationError
from django.core.management.base import BaseCommand, CommandError
from django.db import transaction
from evaluations.access import OBSERVER_GROUP
from evaluations.models import Doctor


class Command(BaseCommand):
    help = "Create the hospital manager (view-only) from temporary environment variables; never reset existing passwords."

    @transaction.atomic
    def handle(self, *args, **options):
        username = os.environ.get("MIYAAR_HOSPITAL_MANAGER_USERNAME", "").strip()
        password = os.environ.get("MIYAAR_HOSPITAL_MANAGER_PASSWORD", "")
        if not username and not password:
            return
        if not username or not password:
            raise CommandError("Set both MIYAAR_HOSPITAL_MANAGER_USERNAME and MIYAAR_HOSPITAL_MANAGER_PASSWORD.")
        if len(username) > 150:
            raise CommandError("Username must not exceed 150 characters.")
        user = User.objects.filter(username=username).first()
        if user:
            if Doctor.objects.filter(account=user).exists() or not user.groups.filter(name=OBSERVER_GROUP).exists():
                raise CommandError("Username already belongs to another account. Choose a new username.")
            self.stdout.write("Hospital manager already exists; password unchanged.")
            return
        user = User(username=username, first_name=os.environ.get("MIYAAR_HOSPITAL_MANAGER_NAME", "مدير المستشفى"))
        try:
            User.username_validator(username)
            validate_password(password, user)
        except ValidationError:
            raise CommandError("Use a valid username and a strong, unique password.")
        user.set_password(password)
        user.save()
        group, _ = Group.objects.get_or_create(name=OBSERVER_GROUP)
        user.groups.add(group)
        self.stdout.write(self.style.SUCCESS("Hospital manager account created. Remove the temporary environment variables."))
