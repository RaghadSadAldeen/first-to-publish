from django.urls import path
from . import views
from .access import home

urlpatterns = [
    path("overview/", views.overview, name="overview"),
    path("", home, name="home"),
    path("manage/", views.manage, name="manage"),
    path("manage/doctors/", views.doctors, name="doctors"),
    path("manage/doctors/new/", views.edit_doctor, name="doctor_new"),
    path("manage/doctors/<int:pk>/", views.edit_doctor, name="doctor_edit"),
    path("manage/doctors/<int:pk>/remove/", views.remove_doctor, name="doctor_remove"),
    path("manage/accounts/new/", views.create_account, name="account_new"),
    path("evaluations/<int:pk>/", views.review, name="review"),
    path("records/<int:pk>/", views.review_detail, name="review_detail"),
    path("incidents/", views.incidents, name="incidents"),
    path("incidents/new/", views.incident_new, name="incident_new"),
    path("reports/", views.report, name="report"),
    path("reports/doctors/<int:pk>/", views.report_doctor, name="report_doctor"),
    path("reports/legacy/", views.legacy_report, name="legacy_report"),
    path("results/", views.results, name="results"),
    path("complaints/", views.complaints, name="complaints"),
    path("complaints/new/", views.complaint_new, name="complaint_new"),
    path("complaints/<int:pk>/", views.complaint_detail, name="complaint_detail"),
    path("profile/", views.profile, name="profile"),
    path("password/", views.ChangePassword.as_view(), name="change_password"),
    path("manage/doctors/<int:pk>/reset-password/", views.reset_password, name="reset_password"),
]



