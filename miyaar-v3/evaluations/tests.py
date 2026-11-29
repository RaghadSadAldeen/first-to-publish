from datetime import date
from django.contrib.auth.models import Group, User
from django.test import TestCase
from django.urls import reverse
from .models import Doctor, ReviewRecord, ReviewRevision
from .rubric import RUBRICS


class ThreePathTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.admin = User.objects.create_superuser("admin", password="admin12345")
        cls.developer = User.objects.create_user("developer", password="test4567!")
        cls.developer.groups.add(Group.objects.get_or_create(name="miyaar_developer")[0])
        cls.resident_user = User.objects.create_user("resident", password="test4567!")
        cls.specialist_user = User.objects.create_user("specialist", password="test4567!")
        cls.other_user = User.objects.create_user("other", password="test4567!")
        cls.resident = Doctor.objects.create(name="المقيم", account=cls.resident_user)
        cls.specialist = Doctor.objects.create(name="الأخصائي", account=cls.specialist_user, role="specialist")
        cls.other = Doctor.objects.create(name="مقيم آخر", account=cls.other_user)
        cls.day = date(2026, 11, 13)

    def payload(self, kind, answer="yes"):
        data = {f"answer_{key}": answer for key, _ in RUBRICS[kind]}
        if answer == "no":
            data.update({f"note_{key}": "سبب تجريبي" for key, _ in RUBRICS[kind]})
        if kind == "resident" and answer == "yes":
            data["note_feedback"] = "مثال تجريبي على تقديم التوجيه"
        return data

    def url(self, doctor):
        return reverse("review", args=[doctor.pk], query={"day": self.day})

    def test_hierarchy_who_evaluates_whom(self):
        for user, kind, allowed, forbidden in (
            (self.admin, "director", (self.resident, self.specialist), ()),
            (self.specialist_user, "specialist", (self.resident,), (self.specialist,)),
            (self.resident_user, "resident", (self.specialist,), (self.other,)),
        ):
            self.client.force_login(user)
            self.assertRedirects(self.client.get("/"), reverse("manage"))
            for target in allowed:
                response = self.client.get(self.url(target))
                selected = "director_specialist" if kind == "director" and target.role == "specialist" else kind
                self.assertEqual(len(response.context["form"].rubric_fields), len(RUBRICS[selected]))
                self.assertEqual(self.client.post(self.url(target), self.payload(selected)).status_code, 302)
            for target in forbidden:
                self.assertEqual(self.client.get(self.url(target)).status_code, 404)
        self.assertEqual(ReviewRecord.objects.count(), 4)

    def test_resident_evaluates_specialists_only(self):
        self.client.force_login(self.resident_user)
        self.assertRedirects(self.client.get("/"), reverse("manage"))
        self.assertEqual(self.client.get(self.url(self.specialist)).status_code, 200)
        self.assertEqual(self.client.post(self.url(self.specialist), self.payload("resident")).status_code, 302)
        self.assertEqual(self.client.get(self.url(self.other)).status_code, 404)
        self.assertEqual(self.client.get(reverse("report")).status_code, 200)

    def test_percentage_unspecified_and_version_history(self):
        self.client.force_login(self.specialist_user)
        payload = self.payload("specialist")
        keys = list(RUBRICS["specialist"])
        payload[f"answer_{keys[0][0]}"] = "no"
        payload[f"answer_{keys[1][0]}"] = "unspecified"
        payload[f"note_{keys[0][0]}"] = "ملاحظة موثّقة"
        self.client.post(self.url(self.resident), payload)
        record = ReviewRecord.objects.get()
        self.assertEqual(record.percentage, 90)
        self.assertEqual(record.counts, {"yes": 9, "no": 1, "unspecified": 1})
        self.client.post(self.url(self.resident), self.payload("specialist", "unspecified"))
        record.refresh_from_db()
        self.assertIsNone(record.percentage)
        self.assertEqual(ReviewRecord.objects.count(), 1)
        self.assertEqual(ReviewRevision.objects.count(), 2)
        self.assertEqual(record.revisions.last().entries[0]["note"], "ملاحظة موثّقة")

    def test_rejects_incomplete_or_invalid_answers(self):
        self.client.force_login(self.admin)
        payload = self.payload("director")
        payload["answer_attendance"] = "10"
        self.assertEqual(self.client.post(self.url(self.resident), payload).status_code, 200)
        self.assertFalse(ReviewRecord.objects.exists())
        self.assertEqual(self.client.post(self.url(self.resident), {}).status_code, 200)
        self.assertFalse(ReviewRecord.objects.exists())

    def test_results_and_revisions_are_private(self):
        self.client.force_login(self.admin)
        self.client.post(self.url(self.resident), self.payload("director"))
        record = ReviewRecord.objects.get()
        detail = reverse("review_detail", args=[record.pk])
        self.client.force_login(self.resident_user)
        self.assertEqual(self.client.get(detail).status_code, 200)
        self.client.force_login(self.other_user)
        self.assertEqual(self.client.get(detail).status_code, 404)
        self.assertEqual(self.client.get(reverse("incidents")).status_code, 403)
        self.assertEqual(self.client.get(reverse("doctors")).status_code, 403)

    def test_reports_and_templates(self):
        self.client.force_login(self.admin)
        self.client.post(self.url(self.resident), self.payload("director"))
        for query in ({"mode": "day", "day": self.day}, {"mode": "week", "day": self.day},
                      {"mode": "month", "month": "2026-11"}):
            response = self.client.get(reverse("report", query=query))
            self.assertEqual(response.status_code, 200)
            self.assertEqual(response.context["rows"][0]["percentage"], 100)
        for route in ("manage", "doctors", "incidents", "legacy_report"):
            self.assertEqual(self.client.get(reverse(route)).status_code, 200)
        self.client.force_login(self.resident_user)
        self.assertEqual(self.client.get(reverse("results")).status_code, 200)

    def test_separate_incident_entry_redirects_to_unified_flow(self):
        self.client.force_login(self.admin)
        self.assertRedirects(self.client.get(reverse("incident_new")), reverse("manage"))
        response = self.client.get(self.url(self.resident))
        self.assertContains(response, 'name="event_note"', count=1)
        self.assertNotContains(response, 'href="/incidents/new/"')
        self.assertNotContains(self.client.get(reverse("incidents")), 'href="/incidents/new/"')

    def test_resident_does_not_see_specialist_name_but_director_does(self):
        Doctor.objects.filter(pk=self.specialist.pk).update(name="د. سمير الفريد")
        self.specialist.refresh_from_db()
        self.client.force_login(self.specialist_user)
        self.client.post(self.url(self.resident), self.payload("specialist"))
        record = ReviewRecord.objects.get()
        detail = reverse("review_detail", args=[record.pk])
        self.client.force_login(self.resident_user)
        for page in (self.client.get(reverse("results", query={"mode": "day", "day": self.day})), self.client.get(detail)):
            self.assertEqual(page.status_code, 200)
            self.assertContains(page, "أخصائي")
            self.assertNotContains(page, self.specialist.name)
            self.assertNotContains(page, "specialist<")
        with self.settings(SHOW_EVALUATOR_NAME_TO_DOCTOR=True):
            self.assertContains(self.client.get(detail), self.specialist.name)
        self.client.force_login(self.admin)
        report = self.client.get(reverse("report", query={"mode": "day", "day": self.day}))
        self.assertContains(report, self.resident.name)
        self.assertContains(report, self.specialist.name)
        self.assertContains(self.client.get(detail), self.specialist.name)
        self.client.force_login(self.specialist_user)
        self.assertContains(self.client.get(detail), self.specialist.name)

    def test_director_name_shows_on_profile_and_to_doctors(self):
        self.client.force_login(self.admin)
        response = self.client.post(reverse("profile"), {"first_name": "سامي", "last_name": "الحلو"})
        self.assertRedirects(response, reverse("profile"))
        self.assertContains(self.client.get(reverse("profile")), "سامي الحلو")
        self.assertNotContains(self.client.get(reverse("profile")), "الأطباء المرتبطون بي")
        self.client.force_login(self.resident_user)
        self.assertContains(self.client.get(reverse("results")), "سامي الحلو")
        self.assertEqual(self.client.get(reverse("profile")).status_code, 200)
        self.client.force_login(self.admin)
        self.client.post(self.url(self.resident), self.payload("director"))
        self.client.force_login(self.resident_user)
        self.assertContains(self.client.get(reverse("results")), "سامي الحلو")

    def test_new_doctor_is_linked_to_director(self):
        self.client.force_login(self.developer)
        self.client.post(reverse("doctor_new"), {
            "name": "مقيم جديد", "role": "resident", "active": "on",
            "username": "new_res", "password1": "example4567!", "password2": "example4567!"})
        self.assertEqual(Doctor.objects.get(name="مقيم جديد").added_by, self.developer)

    def test_reset_password_and_change_password(self):
        self.client.force_login(self.developer)
        response = self.client.post(reverse("reset_password", args=[self.resident.pk]), follow=True)
        text = " ".join(str(m) for m in response.context["messages"])
        self.assertIn("resident", text)
        temporary = text.split("): ")[1].split(" ")[0]
        self.resident_user.refresh_from_db()
        self.assertTrue(self.resident_user.check_password(temporary))
        self.assertEqual(self.client.get(reverse("reset_password", args=[self.resident.pk])).status_code, 405)
        self.client.force_login(self.specialist_user)
        self.assertEqual(self.client.post(reverse("reset_password", args=[self.resident.pk])).status_code, 403)
        self.client.force_login(self.resident_user)
        self.assertEqual(self.client.get(reverse("change_password")).status_code, 200)
        response = self.client.post(reverse("change_password"), {
            "old_password": temporary, "new_password1": "brandNew7788!", "new_password2": "brandNew7788!"})
        self.assertRedirects(response, reverse("profile"), fetch_redirect_response=False)
        self.resident_user.refresh_from_db()
        self.assertTrue(self.resident_user.check_password("brandNew7788!"))

    def test_period_average_uses_individual_review_percentages(self):
        self.client.force_login(self.specialist_user)
        payload = self.payload("specialist")
        payload["answer_patient_knowledge"] = "no"
        payload["note_patient_knowledge"] = "سبب تجريبي"
        payload["answer_registers"] = "unspecified"
        self.client.post(self.url(self.resident), payload)
        second = self.payload("specialist", "unspecified")
        second["answer_patient_knowledge"] = "yes"
        self.client.post(reverse("review", args=[self.resident.pk], query={"day": "2026-11-12"}), second)
        self.client.force_login(self.admin)
        response = self.client.get(reverse("report", query={"mode": "week", "day": self.day}))
        self.assertEqual(response.context["rows"][0]["percentage"], 95)
        self.assertEqual(response.context["rows"][0]["count"], 2)
        self.assertNotContains(response, "النسبة =")
        self.assertNotContains(response, "التقييمات الموثّقة")

    def test_doctor_and_login_created_in_one_step_and_can_be_deactivated(self):
        self.client.force_login(self.developer)
        response = self.client.post(reverse("doctor_new"), {
            "name": "طبيب جديد", "role": "specialist", "active": "on",
            "username": "new_specialist", "password1": "example4567!", "password2": "example4567!",
        })
        self.assertRedirects(response, reverse("doctors"))
        doctor = Doctor.objects.get(name="طبيب جديد")
        self.assertTrue(doctor.account.check_password("example4567!"))
        self.assertEqual(doctor.role, "specialist")
        self.client.post(reverse("doctor_edit", args=[doctor.pk]), {
            "name": doctor.name, "role": doctor.role, "username": doctor.account.username,
        })
        doctor.refresh_from_db()
        self.assertFalse(doctor.active)
        self.assertNotContains(self.client.get(reverse("overview")), doctor.name)

    def test_inline_event_is_saved_with_revisions(self):
        self.client.force_login(self.admin)
        payload = dict(self.payload("director"), event_note="حدث تجريبي وإجراء")
        self.assertContains(self.client.get(self.url(self.resident)), "سجل الأحداث والإجراءات")
        self.client.post(self.url(self.resident), payload)
        record = ReviewRecord.objects.get()
        self.assertEqual(record.event_note, payload["event_note"])
        self.assertEqual(record.revisions.get().event_note, payload["event_note"])
        self.assertContains(self.client.get(reverse("incidents")), payload["event_note"])
        self.assertContains(self.client.get(reverse("review_detail", args=[record.pk])), payload["event_note"])
        self.client.force_login(self.specialist_user)
        payload = dict(self.payload("specialist"), event_note="غير مسموح")
        self.client.post(self.url(self.resident), payload)
        self.assertEqual(ReviewRecord.objects.get(evaluator=self.specialist_user).event_note, "")


class DirectorAmendmentTests(ThreePathTests):
    def test_no_requires_a_note_and_does_not_save_partial_review(self):
        self.client.force_login(self.admin)
        payload = self.payload("director")
        payload["answer_attendance"] = "no"
        response = self.client.post(self.url(self.resident), payload)
        self.assertEqual(response.status_code, 200)
        self.assertIn("note_attendance", response.context["form"].errors)
        self.assertFalse(ReviewRecord.objects.exists())
        payload["note_attendance"] = "   "
        self.assertEqual(self.client.post(self.url(self.resident), payload).status_code, 200)
        self.assertFalse(ReviewRecord.objects.exists())
        payload["note_attendance"] = "تأخر عن موعد الدوام"
        self.assertEqual(self.client.post(self.url(self.resident), payload).status_code, 302)

    def test_resident_feedback_requires_example(self):
        self.client.force_login(self.resident_user)
        payload = self.payload("resident")
        del payload["note_feedback"]
        response = self.client.post(self.url(self.specialist), payload)
        self.assertIn("note_feedback", response.context["form"].errors)
        self.assertFalse(ReviewRecord.objects.exists())

    def test_edit_window_expires_after_seven_days(self):
        from datetime import timedelta
        from django.utils import timezone
        self.client.force_login(self.admin)
        self.client.post(self.url(self.resident), self.payload("director"))
        record = ReviewRecord.objects.get()
        ReviewRecord.objects.filter(pk=record.pk).update(created_at=timezone.now() - timedelta(days=7, seconds=1))
        response = self.client.post(self.url(self.resident), self.payload("director", "unspecified"))
        self.assertEqual(response.status_code, 403)
        self.assertEqual(record.revisions.count(), 1)
        self.assertRedirects(self.client.get(self.url(self.resident)), reverse("review_detail", args=[record.pk]))

    def test_resident_identity_is_hidden_in_received_review_and_history(self):
        Doctor.objects.filter(pk=self.resident.pk).update(name="اسم مقيم مميز")
        self.resident.refresh_from_db()
        self.client.force_login(self.resident_user)
        self.client.post(self.url(self.specialist), self.payload("resident"))
        record = ReviewRecord.objects.get()
        self.client.force_login(self.specialist_user)
        detail = self.client.get(reverse("review_detail", args=[record.pk]))
        self.assertNotContains(detail, self.resident.name)
        self.assertNotContains(detail, ">resident<")
        self.assertContains(detail, "مقيم")
        self.assertNotContains(self.client.get(reverse("report", query={"mode": "day", "day": self.day})), self.resident.name)
        self.client.force_login(self.admin)
        self.assertContains(self.client.get(reverse("review_detail", args=[record.pk])), self.resident.name)

    def test_complaints_are_private_and_do_not_affect_scores(self):
        from .models import PatientComplaint
        self.client.force_login(self.resident_user)
        payload = {
            "doctor": self.other.pk, "date": self.day.isoformat(), "ward": "قسم تجريبي",
            "patient_name": "مريض تجريبي", "complaint_type": "medication",
            "description": "شكوى تجريبية", "shift": "B", "specific_staff_member": "موظف تجريبي",
        }
        response = self.client.post(reverse("complaint_new"), payload)
        complaint = PatientComplaint.objects.get()
        self.assertEqual(complaint.doctor, self.resident)
        self.assertEqual(complaint.recorded_by, self.resident_user)
        detail_url = reverse("complaint_detail", args=[complaint.pk])
        self.assertRedirects(response, detail_url)
        self.assertContains(self.client.get(reverse("complaints", query={"mode": "day", "day": self.day})), payload["patient_name"])
        self.assertFalse(ReviewRecord.objects.exists())
        self.client.force_login(self.other_user)
        self.assertEqual(self.client.get(detail_url).status_code, 404)
        self.assertNotContains(self.client.get(reverse("complaints", query={"mode": "day", "day": self.day})), payload["patient_name"])
        self.client.force_login(self.specialist_user)
        for route in ("complaints", "complaint_new"):
            self.assertEqual(self.client.get(reverse(route)).status_code, 403)
        self.assertEqual(self.client.get(detail_url).status_code, 403)
        self.client.force_login(self.admin)
        self.assertContains(self.client.get(detail_url), payload["patient_name"])
        self.assertContains(self.client.get(reverse("complaints", query={"mode": "day", "day": self.day})), payload["patient_name"])



class ProfileAndRemovalTests(TestCase):
    setUpTestData = classmethod(ThreePathTests.setUpTestData.__func__)
    payload = ThreePathTests.payload
    url = ThreePathTests.url

    def test_password_link_is_on_each_profile_and_sidebar_is_simplified(self):
        for user in (self.admin, self.resident_user, self.specialist_user):
            self.client.force_login(user)
            profile = self.client.get(reverse("profile"))
            self.assertEqual(profile.status_code, 200)
            self.assertContains(profile, 'href="/password/"', count=1)
            self.assertNotContains(profile, "الأطباء المرتبطون بي")
            dashboard = self.client.get(reverse("manage"))
            self.assertNotContains(dashboard, 'href="/password/"')
            self.assertNotContains(dashboard, "تبديل الحساب")

    def test_remove_unused_doctor_and_account_after_confirmation(self):
        self.client.force_login(self.developer)
        url = reverse("doctor_remove", args=[self.other.pk])
        self.assertContains(self.client.get(url), "تأكيد إزالة الطبيب")
        self.assertTrue(Doctor.objects.filter(pk=self.other.pk).exists())
        self.assertRedirects(self.client.post(url), reverse("doctors"))
        self.assertFalse(Doctor.objects.filter(pk=self.other.pk).exists())
        self.assertFalse(User.objects.filter(pk=self.other_user.pk).exists())

    def test_removal_rolls_back_when_account_has_authored_records(self):
        self.client.force_login(self.specialist_user)
        self.client.post(self.url(self.resident), self.payload("specialist"))
        self.client.force_login(self.developer)
        response = self.client.post(reverse("doctor_remove", args=[self.specialist.pk]))
        self.assertRedirects(response, reverse("doctor_edit", args=[self.specialist.pk]))
        self.assertTrue(Doctor.objects.filter(pk=self.specialist.pk).exists())
        self.assertTrue(User.objects.filter(pk=self.specialist_user.pk).exists())
        self.assertEqual(ReviewRecord.objects.count(), 1)

    def test_legacy_evaluations_are_preserved_and_removal_is_admin_only(self):
        from .models import Criterion, Evaluation
        criterion = Criterion.objects.create(name="معيار قديم")
        Evaluation.objects.create(
            doctor=self.other, evaluator=self.admin, criterion=criterion, score=4, date=self.day
        )
        self.client.force_login(self.resident_user)
        url = reverse("doctor_remove", args=[self.other.pk])
        self.assertEqual(self.client.post(url).status_code, 403)
        self.client.force_login(self.developer)
        self.assertEqual(self.client.post(url).status_code, 302)
        self.assertTrue(Doctor.objects.filter(pk=self.other.pk).exists())
        self.assertEqual(Evaluation.objects.count(), 1)

