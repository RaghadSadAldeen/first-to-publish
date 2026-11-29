from django.conf import settings
from django.db import migrations


def grant_supervisor_access(apps, schema_editor):
    db = schema_editor.connection.alias
    user_model = apps.get_model(settings.AUTH_USER_MODEL)
    group_model = apps.get_model("auth", "Group")
    group, _ = group_model.objects.using(db).get_or_create(name="الأطباء المقيّمون")
    for supervisor in user_model.objects.using(db).filter(username="supervisor"):
        supervisor.groups.add(group)


class Migration(migrations.Migration):
    dependencies = [("evaluations", "0002_roles_and_publication")]
    operations = [migrations.RunPython(grant_supervisor_access, migrations.RunPython.noop)]

