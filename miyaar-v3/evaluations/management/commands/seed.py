from django.contrib.auth.models import User
from django.core.management.base import BaseCommand
from django.db import transaction
from evaluations.models import Doctor


class Command(BaseCommand):
    help = "ينشئ حسابات تجربة للمسارات الثلاثة."

    @transaction.atomic
    def handle(self, *args, **options):
        if not User.objects.filter(username="admin").exists():
            User.objects.create_superuser("admin", password="admin12345", first_name="المدير", last_name="الطبي")
        director = User.objects.get(username="admin")
        for username, password, name, role in (
            ("doctor_demo", "doctor12345", "د. ليان (تجريبي)", "resident"),
            ("specialist_demo", "specialist12345", "د. سامر (تجريبي)", "specialist"),
        ):
            account = User.objects.filter(username=username).first()
            if account is None:
                account = User.objects.create_user(username, password=password)
            Doctor.objects.get_or_create(account=account, defaults={
                "name": name, "role": role, "specialty": "الطب الباطني", "added_by": director,
            })
        self.stdout.write(self.style.SUCCESS("حسابات التجربة جاهزة."))

