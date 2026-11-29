from django import forms
from django.contrib.auth.forms import UserCreationForm
from django.contrib.auth.models import User
from django.db.models import Q
from django.utils import timezone

from .models import Doctor, PatientComplaint
from .rubric import ADMINISTRATIVE, ANSWER_CHOICES, RUBRICS


class DoctorForm(forms.ModelForm):
    username = forms.CharField(label="اسم المستخدم", max_length=150)
    password1 = forms.CharField(label="كلمة المرور", widget=forms.PasswordInput, required=False)
    password2 = forms.CharField(label="تأكيد كلمة المرور", widget=forms.PasswordInput, required=False)

    class Meta:
        model = Doctor
        fields = ("name", "role", "active")
        labels = {"active": "فعّال ويظهر في التقييمات"}
        help_texts = {"active": "إلغاء التفعيل يخفي الطبيب من التقييمات الجديدة مع حفظ سجله."}

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        account = self.instance.account
        if account:
            self.fields["username"].initial = account.username
            del self.fields["password1"]
            del self.fields["password2"]
        else:
            self.fields["password1"].required = True
            self.fields["password2"].required = True
        self.order_fields(("name", "role", "username", "password1", "password2", "active"))

    def clean_username(self):
        username = self.cleaned_data["username"]
        User.username_validator(username)
        if User.objects.filter(username=username).exclude(pk=self.instance.account_id).exists():
            raise forms.ValidationError("اسم المستخدم مستخدم بالفعل.")
        return username

    def clean(self):
        data = super().clean()
        if "password1" in self.fields:
            if data.get("password1") != data.get("password2"):
                self.add_error("password2", "كلمتا المرور غير متطابقتين.")
            elif data.get("password1"):
                from django.contrib.auth.password_validation import validate_password
                validate_password(data["password1"], User(username=data.get("username", "")))
        return data

    def save(self, commit=True):
        from django.db import transaction
        if not commit:
            raise ValueError("Doctor and account must be saved together.")
        with transaction.atomic():
            doctor = super().save(commit=False)
            if doctor.account_id:
                account = doctor.account
                account.username = self.cleaned_data["username"]
                account.save(update_fields=["username"])
            else:
                doctor.account = User.objects.create_user(
                    self.cleaned_data["username"], password=self.cleaned_data["password1"]
                )
            doctor.save()
        return doctor


class ResidentAccountForm(UserCreationForm):
    doctor = forms.ModelChoiceField(
        label="الطبيب", queryset=Doctor.objects.filter(active=True, account__isnull=True)
    )
    field_order = ("doctor", "username", "password1", "password2")


class ReviewForm(forms.Form):
    def __init__(self, kind, *args, review=None, **kwargs):
        super().__init__(*args, **kwargs)
        self.kind = kind
        saved = {entry["key"]: entry for entry in review.entries} if review else {}
        if kind in ("director", "director_specialist"):
            self.fields["event_note"] = forms.CharField(
                label="سجل الأحداث والإجراءات", required=False, max_length=4000,
                initial=review.event_note if review else "",
                widget=forms.Textarea(attrs={"rows": 4, "placeholder": "اكتب تفاصيل الحدث والإجراء المتخذ، إذا وُجد…"}),
            )
        self.rubric_fields = []
        self.rubric_rows = []
        for key, title in RUBRICS[kind]:
            entry = saved.get(key, {})
            answer_name, note_name = f"answer_{key}", f"note_{key}"
            self.fields[answer_name] = forms.ChoiceField(
                label=title, choices=ANSWER_CHOICES, initial=entry.get("answer"),
                widget=forms.RadioSelect(attrs={"data-answer": "true"}),
            )
            self.fields[note_name] = forms.CharField(
                label="مثال على الملاحظات والتوجيهات" if kind == "resident" and key == "feedback" else "ملاحظة", required=False, max_length=1000,
                initial=entry.get("note", ""),
                widget=forms.Textarea(attrs={"rows": 2, "placeholder": "وثّق الملاحظة أو تفاصيل المتابعة…"}),
            )
            self.rubric_fields.append((key, title, self[answer_name], self[note_name]))
            group = ""
            if kind == "director":
                group = "الجانب الإداري" if key in {k for k, _ in ADMINISTRATIVE} else "الجانب السريري"
            self.rubric_rows.append({
                "key": key, "title": title, "answer": self[answer_name], "note": self[note_name],
                "group": group, "note_on_yes": kind == "resident" and key == "feedback",
            })

    def clean(self):
        data = super().clean()
        for key, title, answer, note in self.rubric_fields:
            if data.get(answer.name) == "no" and not data.get(note.name, "").strip():
                self.add_error(note.name, "الملاحظة مطلوبة عند اختيار «لا».")
            elif self.kind == "resident" and key == "feedback" and data.get(answer.name) == "yes" and not data.get(note.name, "").strip():
                self.add_error(note.name, "اكتب مثالاً على الملاحظات والتوجيهات.")
        return data

    def entries(self):
        labels = dict(ANSWER_CHOICES)
        return [
            {"key": key, "title": title, "answer": self.cleaned_data[answer.name],
             "label": labels[self.cleaned_data[answer.name]], "note": self.cleaned_data[note.name]}
            for key, title, answer, note in self.rubric_fields
        ]




class ProfileForm(forms.ModelForm):
    class Meta:
        model = User
        fields = ("first_name", "last_name")
        labels = {"first_name": "الاسم الأول", "last_name": "اسم العائلة"}



class PatientComplaintForm(forms.ModelForm):
    class Meta:
        model = PatientComplaint
        fields = ("doctor", "date", "ward", "patient_name", "complaint_type", "description", "shift", "specific_staff_member")
        widgets = {
            "date": forms.DateInput(format="%Y-%m-%d", attrs={"type": "date"}),
            "description": forms.Textarea(attrs={"rows": 4}),
            "shift": forms.TextInput(attrs={"placeholder": "A / B / C"}),
            "specific_staff_member": forms.Textarea(attrs={"rows": 3, "placeholder": "اكتب أسماء الطاقم الموجود في الشفت…"}),
        }

    def __init__(self, *args, resident=None, **kwargs):
        super().__init__(*args, **kwargs)
        if resident:
            del self.fields["doctor"]
        else:
            self.fields["doctor"].queryset = Doctor.objects.filter(role="resident", active=True)

    def clean_date(self):
        day = self.cleaned_data["date"]
        if day > timezone.localdate():
            raise forms.ValidationError("اختر تاريخ اليوم أو تاريخاً سابقاً.")
        return day



