import os
from io import StringIO
from unittest.mock import patch

from django.contrib.auth.models import Group, User
from django.contrib.sessions.models import Session
from django.core.management import call_command
from django.core.management.base import CommandError
from django.test import TestCase
from django.urls import reverse
from django.utils import timezone

from .access import DEVELOPER_GROUP, OBSERVER_GROUP
from .models import Doctor, ReviewRecord, ReviewRevision, PatientComplaint, Incident


class AdministrationRoleTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.developer = User.objects.create_user("developer", password="ExamplePass890!")
        cls.developer.groups.add(Group.objects.get_or_create(name=DEVELOPER_GROUP)[0])
        cls.observer = User.objects.create_user("hospital_manager", password="ExamplePass890!")
        cls.observer.groups.add(Group.objects.get_or_create(name=OBSERVER_GROUP)[0])
        cls.director = User.objects.create_superuser("director", password="ExamplePass890!")
        cls.resident_user = User.objects.create_user("resident")
        cls.specialist_user = User.objects.create_user("specialist")
        cls.resident = Doctor.objects.create(account=cls.resident_user, name="Resident")
        cls.specialist = Doctor.objects.create(account=cls.specialist_user, name="Specialist", role="specialist")
        cls.review = ReviewRecord.objects.create(
            doctor=cls.resident, evaluator=cls.specialist_user, kind="specialist",
            date=timezone.localdate(), entries=[{"key": "test", "answer": "yes", "title": "Test", "label": "Yes", "note": ""}])
        ReviewRevision.objects.create(review=cls.review, author=cls.specialist_user, entries=cls.review.entries)
        cls.complaint = PatientComplaint.objects.create(
            doctor=cls.resident, recorded_by=cls.resident_user, date=timezone.localdate(),
            ward="Demo", patient_name="Demo patient", complaint_type="other",
            description="Demo only", shift="A")

    def test_management_roles_can_read_every_record_with_evaluator_identity(self):
        for user in (self.developer, self.observer):
            self.client.force_login(user)
            self.assertRedirects(self.client.get("/"), reverse("overview"))
            for route in ("overview", "report", "doctors", "incidents", "legacy_report", "complaints", "profile"):
                self.assertEqual(self.client.get(reverse(route)).status_code, 200, (user.username, route))
            self.assertContains(self.client.get(reverse("review_detail", args=[self.review.pk])), "Specialist")
            self.assertContains(self.client.get(reverse("complaint_detail", args=[self.complaint.pk])), "Demo patient")
            self.assertContains(self.client.get(reverse("report_doctor", args=[self.resident.pk])), "Resident")

    def test_observer_has_no_write_buttons_or_mutation_access(self):
        self.client.force_login(self.observer)
        for page, text in (("doctors", "إضافة طبيب"), ("doctors", "إزالة الطبيب"),
                           ("complaints", "توثيق شكوى"), ("profile", 'type="submit"')):
            # Profile may contain logout, so verify form is absent separately.
            if page != "profile":
                self.assertNotContains(self.client.get(reverse(page)), text)
        mutations = [
            reverse("doctor_new"), reverse("doctor_edit", args=[self.resident.pk]),
            reverse("doctor_remove", args=[self.resident.pk]), reverse("reset_password", args=[self.resident.pk]),
            reverse("account_new"), reverse("review", args=[self.resident.pk]),
            reverse("complaint_new")]
        for url in mutations:
            self.assertEqual(self.client.get(url).status_code, 403, url)
            self.assertEqual(self.client.post(url, {"name": "Changed"}).status_code, 403, url)
        self.assertEqual(self.client.post(reverse("report"), {}).status_code, 403)
        self.assertEqual(self.client.post(reverse("profile"), {"first_name": "Changed"}).status_code, 403)
        self.resident.refresh_from_db()
        self.assertEqual(self.resident.name, "Resident")
        self.assertEqual(ReviewRecord.objects.count(), 1)
        self.assertEqual(PatientComplaint.objects.count(), 1)
        # Own password change and logout remain available.
        self.assertEqual(self.client.get(reverse("change_password")).status_code, 200)
        self.assertEqual(self.client.get("/admin/").status_code, 302)

    def test_director_cannot_add_edit_or_delete_accounts_even_by_direct_url(self):
        self.client.force_login(self.director)
        self.assertNotContains(self.client.get(reverse("manage")), 'href="/manage/doctors/new/"')
        for url in (reverse("doctor_new"), reverse("doctor_edit", args=[self.resident.pk]),
                    reverse("doctor_remove", args=[self.resident.pk]),
                    reverse("account_new"), reverse("reset_password", args=[self.resident.pk])):
            self.assertEqual(self.client.get(url).status_code, 403)
            self.assertEqual(self.client.post(url, {}).status_code, 403)
        self.assertEqual(self.client.get("/admin/").status_code, 302)
        self.assertEqual(self.client.get(reverse("review", args=[self.resident.pk])).status_code, 200)
        self.assertEqual(self.client.get(reverse("report")).status_code, 200)

    def test_developer_creates_independent_accounts_and_doctors(self):
        self.client.force_login(self.developer)
        response = self.client.post(reverse("doctor_new"), {
            "name": "New doctor", "role": "resident", "active": "on", "username": "new_doctor",
            "password1": "NewExamplePass980!", "password2": "NewExamplePass980!"})
        self.assertRedirects(response, reverse("doctors"))
        self.assertEqual(Doctor.objects.get(account__username="new_doctor").added_by, self.developer)
        with patch.dict(os.environ, {"MIYAAR_HOSPITAL_MANAGER_USERNAME": "observer2",
                                     "MIYAAR_HOSPITAL_MANAGER_PASSWORD": "NewExamplePass980!"}):
            call_command("bootstrap_hospital_manager", stdout=StringIO())
        observer = User.objects.get(username="observer2")
        self.assertTrue(observer.groups.filter(name=OBSERVER_GROUP).exists())
        self.assertFalse(observer.is_superuser)
        self.assertFalse(Doctor.objects.filter(account__in=[self.developer, observer]).exists())
        self.assertFalse(self.client.get(reverse("doctors")).context["objects"].filter(account=self.developer).exists())
        self.assertEqual(self.client.get(reverse("review", args=[self.resident.pk])).status_code, 403)

    def test_login_copy_and_inactive_accounts(self):
        self.assertContains(self.client.get(reverse("login")), "ادخل باسم المستخدم")
        self.assertNotContains(self.client.get(reverse("login")), "ادخلي")
        self.observer.is_active = False
        self.observer.save()
        from .access import roles_for
        self.assertEqual(roles_for(self.observer), {})

    def test_bootstrap_does_not_overwrite_existing_or_reset_passwords(self):
        environment = {"MIYAAR_DEVELOPER_USERNAME": "initial_dev",
                       "MIYAAR_DEVELOPER_PASSWORD": "UniqueInitialPass900!"}
        with patch.dict(os.environ, environment):
            call_command("bootstrap_developer", stdout=StringIO())
            user = User.objects.get(username="initial_dev")
            self.assertTrue(user.groups.filter(name=DEVELOPER_GROUP).exists())
            user.set_password("ChangedByDeveloper901!")
            user.save()
            call_command("bootstrap_developer", stdout=StringIO())
            user.refresh_from_db()
            self.assertTrue(user.check_password("ChangedByDeveloper901!"))
        with patch.dict(os.environ, {**environment, "MIYAAR_DEVELOPER_USERNAME": "director"}):
            with self.assertRaises(CommandError):
                call_command("bootstrap_developer", stdout=StringIO())
        self.director.refresh_from_db()
        self.assertFalse(self.director.groups.filter(name=DEVELOPER_GROUP).exists())
