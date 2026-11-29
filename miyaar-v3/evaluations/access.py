from functools import wraps

from django.conf import settings
from django.contrib.auth.decorators import login_required
from django.core.exceptions import PermissionDenied
from django.shortcuts import redirect, render

from .models import Doctor

# مين بيقيّم مين:
#   المدير الطبي ← الأخصائيين والمقيمين
#   الأخصائي     ← المقيمين
#   المقيم       ← يقيّم الأخصائيين ويشوف نتائجه
EVALUATES = {"director": ("resident", "specialist"), "specialist": ("resident",), "resident": ("specialist",)}
HIDDEN_FROM_DOCTOR = {"specialist": "أخصائي", "resident": "مقيم"}
DEVELOPER_GROUP = "miyaar_developer"
OBSERVER_GROUP = "miyaar_hospital_manager"


def is_developer(user):
    return user.is_authenticated and user.is_active and user.groups.filter(name=DEVELOPER_GROUP).exists()


def roles_for(user):
    if not user.is_authenticated or not user.is_active:
        return {}
    groups = set(user.groups.values_list("name", flat=True))
    if DEVELOPER_GROUP in groups or OBSERVER_GROUP in groups:
        developer = DEVELOPER_GROUP in groups
        return {"all_records": True, "directory": True, "profile": True,
                "developer": developer, "manage": developer, "overview": True,
                "kind": "developer" if developer else "hospital_manager",
                "label": "مطور النظام" if developer else "مدير المستشفى",
                "name": user.get_full_name() or user.get_username()}
    if user.is_superuser:
        return {"all_records": True, "directory": True, "profile": True,
                "evaluate": True, "label": "المدير الطبي", "kind": "director",
                "name": user.get_full_name() or user.get_username()}
    doctor = Doctor.objects.filter(account=user, active=True).first()
    if doctor:
        return {
            "profile": True, "results": doctor, "evaluate": doctor.role in EVALUATES, "kind": doctor.role,
            "complaints": doctor.role == "resident",
            "label": doctor.get_role_display(), "name": doctor.name,
        }
    return {}


def evaluator_label(record, viewer):
    """اسم المقيّم كما بيظهر للمشاهد. الطبيب المُقيَّم ما بيشوف اسم الأخصائي/المقيم
    إلا إذا SHOW_EVALUATOR_NAME_TO_DOCTOR=True. المدير والمقيّم نفسه بيشوفوا الاسم دايماً."""
    if (record.kind in HIDDEN_FROM_DOCTOR and record.doctor.account_id == viewer.pk
            and not settings.SHOW_EVALUATOR_NAME_TO_DOCTOR):
        return HIDDEN_FROM_DOCTOR[record.kind]
    return record.evaluator_name


def navigation(request):
    return {"roles": roles_for(request.user)}


def require_role(*allowed):
    def decorate(view):
        @login_required
        @wraps(view)
        def wrapped(request, *args, **kwargs):
            roles = roles_for(request.user)
            if roles.get("kind") == "hospital_manager" and request.method not in ("GET", "HEAD", "OPTIONS"):
                raise PermissionDenied
            if not any(roles.get(role) for role in allowed):
                raise PermissionDenied
            return view(request, *args, **kwargs)
        return wrapped
    return decorate


@login_required
def home(request):
    roles = roles_for(request.user)
    if roles.get("overview"):
        return redirect("overview")
    if roles.get("evaluate"):
        return redirect("manage")
    if roles.get("results"):
        return redirect("results")
    return render(request, "evaluations/no_role.html")


