from django.conf import settings
from django.core.validators import MaxValueValidator, MinValueValidator
from datetime import timedelta
from django.db import models
from django.utils import timezone


class Doctor(models.Model):
    name = models.CharField("اسم الطبيب", max_length=120)
    account = models.OneToOneField(
        settings.AUTH_USER_MODEL, on_delete=models.SET_NULL,
        null=True, blank=True, verbose_name="حساب الدخول",
    )
    role = models.CharField("المسار", max_length=20, choices=[("resident", "طبيب مقيم"), ("specialist", "أخصائي")], default="resident")
    specialty = models.CharField("التخصص", max_length=120, blank=True)
    active = models.BooleanField("فعّال", default=True)
    added_by = models.ForeignKey(
        settings.AUTH_USER_MODEL, on_delete=models.SET_NULL, null=True, blank=True,
        related_name="added_doctors", editable=False, verbose_name="المدير الذي أضافه",
    )

    class Meta:
        verbose_name = "طبيب"
        verbose_name_plural = "الأطباء"
        ordering = ["name"]

    def __str__(self):
        return self.name


class Criterion(models.Model):
    name = models.CharField("المعيار", max_length=120)
    active = models.BooleanField("فعّال", default=True)

    class Meta:
        verbose_name = "معيار"
        verbose_name_plural = "المعايير"
        ordering = ["id"]

    def __str__(self):
        return self.name


class Evaluation(models.Model):
    doctor = models.ForeignKey(Doctor, on_delete=models.CASCADE, verbose_name="الطبيب")
    criterion = models.ForeignKey(Criterion, on_delete=models.CASCADE, verbose_name="المعيار")
    score = models.PositiveSmallIntegerField(
        "العلامة", validators=[MinValueValidator(1), MaxValueValidator(5)]
    )
    date = models.DateField("التاريخ")
    note = models.CharField("ملاحظة", max_length=255, blank=True)
    evaluator = models.ForeignKey(
        settings.AUTH_USER_MODEL, on_delete=models.PROTECT, verbose_name="المقيِّم"
    )
    share_note = models.BooleanField("مشاركة الملاحظة مع الطبيب", default=False)
    published_at = models.DateTimeField("وقت النشر", null=True, blank=True, editable=False)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        verbose_name = "تقييم"
        verbose_name_plural = "التقييمات"
        ordering = ["-date", "-id"]

    def __str__(self):
        return f"{self.doctor} - {self.criterion}: {self.score}"


class Assignment(models.Model):
    evaluator = models.ForeignKey(
        settings.AUTH_USER_MODEL, on_delete=models.PROTECT, verbose_name="الطبيب المقيّم",
    )
    doctor = models.ForeignKey(Doctor, on_delete=models.PROTECT, verbose_name="الطبيب الخاضع للتقييم")
    date = models.DateField("تاريخ التقييم")
    completed_at = models.DateTimeField("وقت الإرسال", null=True, blank=True, editable=False)

    class Meta:
        ordering = ["-date", "-pk"]
        constraints = [
            models.UniqueConstraint(fields=["evaluator", "doctor", "date"], name="unique_doctor_assignment")
        ]

    def __str__(self):
        return f"{self.doctor} · {self.date}"



class DailyReview(models.Model):
    doctor = models.ForeignKey(Doctor, on_delete=models.PROTECT, related_name="daily_reviews")
    evaluator = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    date = models.DateField()
    total = models.PositiveSmallIntegerField(validators=[MaxValueValidator(100)])
    entries = models.JSONField()
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        ordering = ["-date", "doctor_id"]
        constraints = [
            models.UniqueConstraint(fields=["doctor", "date"], name="one_daily_review_per_doctor"),
            models.CheckConstraint(condition=models.Q(total__lte=100), name="daily_review_total_at_most_100"),
        ]

    def __str__(self):
        return f"{self.doctor} · {self.date}"


class Incident(models.Model):
    doctor = models.ForeignKey(Doctor, on_delete=models.PROTECT, verbose_name="الطبيب المقيم")
    recorded_by = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    date = models.DateField("تاريخ الحدث")
    event_time = models.TimeField("وقت الحدث (اختياري)", null=True, blank=True)
    created_at = models.DateTimeField("وقت التوثيق", auto_now_add=True, null=True)
    department = models.CharField("القسم", max_length=120)
    description = models.TextField("وصف الحدث", max_length=2000)
    action = models.TextField("الإجراء المتخذ (اختياري)", max_length=2000, blank=True)

    class Meta:
        ordering = ["-date", "-pk"]


class ReviewRecord(models.Model):
    doctor = models.ForeignKey(Doctor, on_delete=models.PROTECT, related_name="reviews")
    evaluator = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    kind = models.CharField(max_length=20, choices=[
        ("director", "تقييم المدير الطبي"),
        ("specialist", "تقييم الأخصائي للمقيم"),
        ("resident", "تقييم المقيم للأخصائي"),
    ])
    date = models.DateField()
    entries = models.JSONField()
    event_note = models.TextField("سجل الأحداث والإجراءات", max_length=4000, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        ordering = ["-date", "-pk"]
        constraints = [
            models.UniqueConstraint(fields=["doctor", "evaluator", "kind", "date"], name="unique_review_record")
        ]

    @property
    def evaluator_name(self):
        if self.evaluator.is_superuser:
            return self.evaluator.get_full_name() or "المدير الطبي"
        try:
            return self.evaluator.doctor.name
        except Doctor.DoesNotExist:
            return self.evaluator.get_full_name() or self.evaluator.get_username()

    @property
    def edit_until(self):
        return self.created_at + timedelta(days=7)

    @property
    def can_edit(self):
        return timezone.now() < self.edit_until

    @property
    def counts(self):
        return {answer: sum(item["answer"] == answer for item in self.entries)
                for answer in ("yes", "no", "unspecified")}

    @property
    def percentage(self):
        counts = self.counts
        denominator = counts["yes"] + counts["no"]
        return round(100 * counts["yes"] / denominator, 2) if denominator else None


class ReviewRevision(models.Model):
    review = models.ForeignKey(ReviewRecord, on_delete=models.PROTECT, related_name="revisions")
    author = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    entries = models.JSONField()
    event_note = models.TextField("سجل الأحداث والإجراءات", max_length=4000, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        ordering = ["-created_at", "-pk"]



class PatientComplaint(models.Model):
    doctor = models.ForeignKey(Doctor, on_delete=models.PROTECT, related_name="patient_complaints", verbose_name="الطبيب")
    recorded_by = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    date = models.DateField("التاريخ")
    ward = models.CharField("القسم", max_length=120)
    patient_name = models.CharField("اسم المريض", max_length=160)
    complaint_type = models.CharField("نوع الشكوى", max_length=30, choices=[
        ("neglect", "إهمال"), ("violence", "تعنيف"), ("medication", "زيادة عدد الأدوية"), ("other", "أخرى"),
    ])
    description = models.TextField("تفاصيل الشكوى", max_length=4000)
    shift = models.CharField("شفت", max_length=100)
    specific_staff_member = models.TextField("أسماء الطاقم الموجود في الشفت", max_length=2000, blank=True)
    created_at = models.DateTimeField("وقت التوثيق", auto_now_add=True)

    class Meta:
        ordering = ["-date", "-created_at", "-pk"]



