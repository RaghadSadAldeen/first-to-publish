import calendar
import secrets
from datetime import date, timedelta
from urllib.parse import urlencode

from django.contrib import messages
from django.contrib.auth.models import User
from django.contrib.auth.views import PasswordChangeView
from django.contrib.messages.views import SuccessMessageMixin
from django.db import transaction
from django.db.models.deletion import ProtectedError
from django.db.models import Avg, Count, Q
from django.http import Http404
from django.core.exceptions import PermissionDenied
from django.shortcuts import get_object_or_404, redirect, render
from django.urls import reverse, reverse_lazy
from django.views.decorators.http import require_POST
from django.utils import timezone

from .access import EVALUATES, evaluator_label, require_role, roles_for
from .forms import DoctorForm, PatientComplaintForm, ProfileForm, ResidentAccountForm, ReviewForm
from .models import DailyReview, Doctor, Evaluation, Incident, ReviewRecord, ReviewRevision, PatientComplaint


def _day(raw, fallback):
    try:
        return date.fromisoformat(raw)
    except (TypeError, ValueError):
        return fallback


def _period(request, *, allow_day=True):
    today = timezone.localdate()
    anchor = _day(request.GET.get("day"), today)
    mode = request.GET.get("mode", "week")
    if mode == "month":
        start = _day(f'{request.GET.get("month", "")}-01', anchor.replace(day=1))
        end = start.replace(day=calendar.monthrange(start.year, start.month)[1])
        return {"mode": mode, "start": start, "end": end, "picker": start.isoformat()[:7],
                "anchor": anchor if start <= anchor <= end else start}
    if allow_day and mode == "day":
        return {"mode": mode, "start": anchor, "end": anchor, "picker": anchor.isoformat(), "anchor": anchor}
    try:
        start = anchor - timedelta(days=(anchor.weekday() + 2) % 7)
        end = start + timedelta(days=6)
    except OverflowError:
        anchor = today
        start = anchor - timedelta(days=(anchor.weekday() + 2) % 7)
        end = start + timedelta(days=6)
    return {"mode": "week", "start": start, "end": end, "picker": anchor.isoformat(), "anchor": anchor}


def _report_period(request):
    period = _period(request)
    params = {"mode": period["mode"], "day": period["anchor"].isoformat()}
    if period["mode"] == "month":
        params["month"] = period["picker"]
    return {
        **period, "period_query": urlencode(params),
        "report_modes": (
            {"mode": "day", "label": "يومي"}, {"mode": "week", "label": "أسبوعي"},
            {"mode": "month", "label": "شهري"},
        ),
    }


def _targets(user):
    allowed = EVALUATES.get(roles_for(user).get("kind"), ())
    return Doctor.objects.filter(active=True, role__in=allowed).exclude(account=user)


def _annotate(records, user):
    """يحسب الاسم اللي بيظهر للمشاهد (إخفاء اسم الأخصائي/المقيم عن الطبيب المُقيَّم)."""
    records = list(records)
    for record in records:
        record.shown_evaluator = evaluator_label(record, user)
    return records


def _visible_reviews(user):
    records = ReviewRecord.objects.select_related("doctor", "evaluator", "evaluator__doctor")
    if roles_for(user).get("all_records"):
        return records
    return records.filter(Q(evaluator=user) | Q(doctor__account=user))


def _report_reviews(user):
    records = _visible_reviews(user)
    return records if roles_for(user).get("all_records") else records.filter(evaluator=user)


def _summary(records):
    counts = {"yes": 0, "no": 0, "unspecified": 0}
    for record in records:
        for key, count in record.counts.items():
            counts[key] += count
    percentages = [record.percentage for record in records if record.percentage is not None]
    return {**counts, "percentage": round(sum(percentages) / len(percentages), 2) if percentages else None,
            "count": len(records)}


@require_role("evaluate")
def manage(request):
    today = timezone.localdate()
    day = min(_day(request.GET.get("day"), today), today)
    targets = list(_targets(request.user))
    records = {
        record.doctor_id: record for record in ReviewRecord.objects.filter(evaluator=request.user, date=day)
    }
    completed = sum(doctor.pk in records for doctor in targets)
    return render(request, "evaluations/manage.html", {
        "day": day, "today": today, "resident_count": len(targets), "review_count": completed,
        "pending_count": len(targets) - completed,
        "rows": [(doctor, records.get(doctor.pk)) for doctor in targets],
        "recent": _report_reviews(request.user).order_by("-updated_at")[:4],
    })


@require_role("evaluate")
def review(request, pk):
    doctor = get_object_or_404(_targets(request.user), pk=pk)
    today = timezone.localdate()
    day = _day(request.GET.get("day"), today)
    if day > today:
        raise Http404
    kind = roles_for(request.user)["kind"]
    key = {"doctor": doctor, "evaluator": request.user, "date": day, "kind": kind}
    current = ReviewRecord.objects.filter(**key).first()
    if current and not current.can_edit:
        if request.method == "POST":
            raise PermissionDenied("انتهت مهلة تعديل التقييم.")
        messages.info(request, "انتهت مهلة التعديل بعد ٧ أيام من توثيق التقييم.")
        return redirect("review_detail", pk=current.pk)
    rubric_kind = "director_specialist" if kind == "director" and doctor.role == "specialist" else kind
    form = ReviewForm(rubric_kind, request.POST if request.method == "POST" else None, review=current)
    if request.method == "POST" and form.is_valid():
        with transaction.atomic():
            locked = ReviewRecord.objects.select_for_update().filter(**key).first()
            if locked and not locked.can_edit:
                raise PermissionDenied("انتهت مهلة تعديل التقييم.")
            record, _ = ReviewRecord.objects.update_or_create(**key, defaults={
                "entries": form.entries(), "event_note": form.cleaned_data.get("event_note", ""),
            })
            ReviewRevision.objects.create(
                review=record, author=request.user, entries=record.entries, event_note=record.event_note,
            )
        messages.success(request, "تم حفظ التقييم وتوثيق توقيته. النتيجة متاحة في حساب الطبيب.")
        return redirect(reverse("manage", query={"day": day.isoformat()}))
    return render(request, "evaluations/submit.html", {
        "doctor": doctor, "day": day, "review": current, "form": form,
    })


@require_role("directory")
def doctors(request):
    return render(request, "evaluations/manage_list.html", {
        "objects": Doctor.objects.select_related("account"),
    })


@require_role("manage")
def edit_doctor(request, pk=None):
    doctor = get_object_or_404(Doctor, pk=pk) if pk else None
    form = DoctorForm(request.POST if request.method == "POST" else None, instance=doctor)
    if request.method == "POST" and form.is_valid():
        if doctor is None:
            form.instance.added_by = request.user
        form.save()
        messages.success(request, "تم حفظ ملف الطبيب.")
        return redirect("doctors")
    return render(request, "evaluations/manage_edit.html", {
        "heading": doctor.name if doctor else "إضافة طبيب", "form": form,
    })


@require_role("manage")
def create_account(request):
    form = ResidentAccountForm(request.POST if request.method == "POST" else None)
    if request.method == "POST" and form.is_valid():
        with transaction.atomic():
            account = form.save()
            linked = Doctor.objects.filter(
                pk=form.cleaned_data["doctor"].pk, active=True, account__isnull=True
            ).update(account=account, added_by=request.user)
            if not linked:
                transaction.set_rollback(True)
        if linked:
            messages.success(request, "تم إنشاء الحساب وربطه بالطبيب.")
            return redirect("doctors")
        form.add_error("doctor", "تم ربط حساب بهذا الطبيب. اختر طبيباً آخر.")
    return render(request, "evaluations/manage_edit.html", {"heading": "إنشاء حساب طبيب", "form": form})


@require_role("all_records", "evaluate")
def report(request):
    period = _report_period(request)
    records = list(_report_reviews(request.user).filter(
        date__range=(period["start"], period["end"])
    ))
    grouped = {}
    for record in records:
        grouped.setdefault(record.doctor_id, []).append(record)
    rows = [{"doctor": items[0].doctor, "kinds": sorted({record.get_kind_display() for record in items}),
             "evaluators": sorted({record.evaluator_name for record in items}),
             **_summary(items)} for items in grouped.values()]
    return render(request, "evaluations/report.html", {**period, "rows": rows, "summary": _summary(records)})


@require_role("all_records", "evaluate")
def report_doctor(request, pk):
    doctor = get_object_or_404(Doctor, pk=pk)
    period = _report_period(request)
    records = _report_reviews(request.user).filter(doctor=doctor, date__range=(period["start"], period["end"]))
    return render(request, "evaluations/report_doctor.html", {
        **period, "doctor": doctor, "reviews": _annotate(records, request.user)})


@require_role("all_records", "evaluate", "results")
def review_detail(request, pk):
    record = get_object_or_404(_visible_reviews(request.user), pk=pk)
    record.shown_evaluator = evaluator_label(record, request.user)
    revisions = list(record.revisions.select_related("author"))
    for revision in revisions:
        hidden = record.shown_evaluator != record.evaluator_name
        revision.shown_author = record.shown_evaluator if hidden else revision.author.get_username()
    return render(request, "evaluations/result_detail.html", {"review": record, "revisions": revisions})


@require_role("results")
def results(request):
    doctor = get_object_or_404(Doctor, account=request.user, active=True)
    period = _report_period(request)
    records = _annotate(ReviewRecord.objects.filter(
        doctor=doctor, date__range=(period["start"], period["end"])
    ).select_related("doctor", "evaluator", "evaluator__doctor"), request.user)
    director = User.objects.filter(is_superuser=True, is_active=True).exclude(groups__name="miyaar_developer").exclude(groups__name="miyaar_hospital_manager").first()
    return render(request, "evaluations/results.html", {
        **period, "doctor": doctor, "reviews": records, "summary": _summary(records),
        "director_name": (director.get_full_name() or "المدير الطبي") if director else "المدير الطبي",
    })


@require_role("all_records")
def legacy_report(request):
    period = _report_period(request)
    daily = DailyReview.objects.filter(date__range=(period["start"], period["end"])).select_related("doctor")
    older = Evaluation.objects.filter(date__range=(period["start"], period["end"])).select_related("doctor", "criterion")
    return render(request, "evaluations/legacy.html", {**period, "daily": daily, "older": older})


@require_role("all_records")
def incidents(request):
    return render(request, "evaluations/incidents.html", {
                "incidents": Incident.objects.select_related("doctor", "recorded_by"),
        "review_events": ReviewRecord.objects.filter(kind="director").exclude(event_note="").select_related("doctor", "evaluator"),
    })


@require_role("all_records")
def incident_new(request):
    return redirect("manage" if roles_for(request.user).get("evaluate") else "overview")


@require_role("manage")
@require_POST
def reset_password(request, pk):
    doctor = get_object_or_404(Doctor, pk=pk, account__isnull=False)
    temporary = secrets.token_urlsafe(8)
    doctor.account.set_password(temporary)
    doctor.account.save(update_fields=["password"])
    messages.success(
        request,
        f"كلمة المرور المؤقتة للدكتور {doctor.name} (اسم الدخول {doctor.account.username}): "
        f"{temporary} — سلّمها له وهو يغيّرها من «تغيير كلمة المرور». ما رح تظهر مرة ثانية.",
    )
    return redirect("doctors")


@require_role("profile")
def profile(request):
    if roles_for(request.user).get("kind") != "director":
        if request.method == "POST":
            raise PermissionDenied
        return render(request, "evaluations/profile.html")
    form = ProfileForm(request.POST if request.method == "POST" else None, instance=request.user)
    if request.method == "POST" and form.is_valid():
        form.save()
        messages.success(request, "تم حفظ بياناتك.")
        return redirect("profile")
    doctors = Doctor.objects.filter(active=True)
    return render(request, "evaluations/profile.html", {
        "form": form,
        "specialists": doctors.filter(role="specialist").count(),
        "residents": doctors.filter(role="resident").count(),
    })

class ChangePassword(SuccessMessageMixin, PasswordChangeView):
    template_name = "evaluations/password_change.html"
    success_url = reverse_lazy("profile")
    success_message = "تم تغيير كلمة المرور."


def _visible_complaints(user):
    records = PatientComplaint.objects.select_related("doctor", "recorded_by")
    return records if roles_for(user).get("all_records") else records.filter(doctor__account=user)


@require_role("all_records", "complaints")
def complaints(request):
    period = _report_period(request)
    records = _visible_complaints(request.user).filter(date__range=(period["start"], period["end"]))
    from django.core.paginator import Paginator
    page = Paginator(records, 30).get_page(request.GET.get("page"))
    return render(request, "evaluations/complaints.html", {**period, "page": page})


@require_role("evaluate", "manage", "complaints")
def complaint_new(request):
    if roles_for(request.user).get("kind") == "specialist":
        raise PermissionDenied
    resident = None if roles_for(request.user).get("all_records") else get_object_or_404(
        Doctor, account=request.user, role="resident", active=True
    )
    form = PatientComplaintForm(
        request.POST if request.method == "POST" else None,
        resident=resident, initial={"date": timezone.localdate()},
    )
    if request.method == "POST" and form.is_valid():
        complaint = form.save(commit=False)
        if resident:
            complaint.doctor = resident
        complaint.recorded_by = request.user
        complaint.save()
        messages.success(request, "تم توثيق الشكوى.")
        return redirect("complaint_detail", pk=complaint.pk)
    return render(request, "evaluations/complaint_form.html", {"form": form, "resident": resident})


@require_role("all_records", "complaints")
def complaint_detail(request, pk):
    complaint = get_object_or_404(_visible_complaints(request.user), pk=pk)
    return render(request, "evaluations/complaint_detail.html", {"complaint": complaint})




@require_role("manage")
def remove_doctor(request, pk):
    doctor = get_object_or_404(Doctor, pk=pk)
    if doctor.account_id == request.user.pk or (doctor.account and doctor.account.is_superuser):
        raise PermissionDenied
    if request.method == "POST":
        name = doctor.name
        try:
            with transaction.atomic():
                doctor = get_object_or_404(Doctor.objects.select_for_update(), pk=pk)
                account = doctor.account
                if Evaluation.objects.filter(doctor=doctor).exists():
                    raise ProtectedError("Legacy evaluations are linked to this doctor.", [doctor])
                doctor.delete()
                if account:
                    account.delete()
        except ProtectedError:
            messages.error(request, "هذا الطبيب مرتبط بسجلات محفوظة. يمكن إلغاء تفعيله من «تعديل أو تعطيل».")
            return redirect("doctor_edit", pk=pk)
        messages.success(request, f"تمت إزالة {name} وحساب الدخول المرتبط به.")
        return redirect("doctors")
    return render(request, "evaluations/doctor_remove.html", {"doctor": doctor})


@require_role("all_records")
def overview(request):
    records = _visible_reviews(request.user)
    return render(request, "evaluations/overview.html", {
        "doctor_count": Doctor.objects.filter(active=True).count(),
        "review_count": records.count(),
        "complaint_count": PatientComplaint.objects.count(),
        "recent": _annotate(records.order_by("-updated_at")[:10], request.user),
    })

