from django.conf import settings
from django.db import migrations


def retire_supervisor_demo(apps, schema_editor):
    db = schema_editor.connection.alias
    users = apps.get_model(settings.AUTH_USER_MODEL).objects.using(db)
    doctors = apps.get_model("evaluations", "Doctor").objects.using(db)
    users.filter(
        username="supervisor", is_superuser=False, groups__name="الأطباء المقيّمون"
    ).exclude(pk__in=doctors.filter(account__isnull=False).values("account_id")).update(is_active=False)


class Migration(migrations.Migration):
    dependencies = [("evaluations", "0005_daily_review")]
    operations = [migrations.RunPython(retire_supervisor_demo, migrations.RunPython.noop)]

