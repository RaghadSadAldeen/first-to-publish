from django.contrib import admin

from .models import Criterion, Doctor, Evaluation
from .access import is_developer

# Medical directors must not bypass account-management restrictions via /admin/.
admin.site.has_permission = lambda request: is_developer(request.user) and request.user.is_staff


@admin.register(Doctor)
class DoctorAdmin(admin.ModelAdmin):
    list_display = ("name", "specialty", "active")
    list_filter = ("active",)
    search_fields = ("name",)


@admin.register(Criterion)
class CriterionAdmin(admin.ModelAdmin):
    list_display = ("name", "active")


@admin.register(Evaluation)
class EvaluationAdmin(admin.ModelAdmin):
    list_display = ("date", "doctor", "criterion", "score", "evaluator")
    list_filter = ("date", "doctor", "criterion")


# الأرشيف القديم (المعايير والتقييمات بالنقاط): للعرض فقط حتى ما ينعدّل بالغلط.
for _model_admin in (CriterionAdmin, EvaluationAdmin):
    _model_admin.has_add_permission = lambda self, request: False
    _model_admin.has_change_permission = lambda self, request, obj=None: False
    _model_admin.has_delete_permission = lambda self, request, obj=None: False
