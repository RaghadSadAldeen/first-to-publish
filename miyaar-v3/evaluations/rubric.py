CLINICAL = (
    ("patient_knowledge", "معرفة المرضى وحالاتهم السريرية والاطلاع على ملفاتهم"),
    ("registers", "متابعة المرضى والواجبات اليومية ومراجعة سناجل و ريسترين"),
    ("tests", "متابعة الفحوصات ونتائجها"),
    ("evening_round", "زيارة القسم في الفترة المسائية"),
    ("calls", "الاستجابة للاستدعاءات"),
    ("call_documentation", "توثيق الاستدعاءات والإجراءات المتخذة"),
    ("admissions", "إنجاز الإدخالات المطلوبة (Admissions)"),
    ("documentation", "كتابة الملفات والتقارير (Documentation)"),
    ("teamwork", "التعاون مع الأخصائي والتمريض والزملاء"),
    ("handover", "تسليم الحالات والمهام بالوقت (Handover)"),
    ("clinical_feedback", "الالتزام بالتعليمات والاستفادة من الملاحظات السريرية"),
)
ADMINISTRATIVE = (
    ("attendance", "الالتزام بالدوام والمناوبات"),
    ("presence", "التواجد في القسم ومكان العمل المخصص"),
    ("responsibility", "تحمل المسؤولية وعدم ترك العمل للزملاء دون مبرر"),
    ("administrative_feedback", "الالتزام بالتعليمات والاستفادة من الملاحظات الإدارية السابقة"),
)
SPECIALIST_FEEDBACK = (
    ("patient_follow_up", "الاطلاع على حالات المرضى ومتابعتها"),
    ("supervision", "الإشراف السريري على المقيمين"),
    ("support", "الاستجابة للاستدعاءات وتقديم الدعم عند الحاجة والإجابة على الاستفسارات"),
    ("teaching", "تعليم المقيمين ومناقشة الحالات"),
    ("fairness", "وضوح التعليمات والعدالة في توزيع العمل"),
    ("respect", "التعامل باحترام ومهنية مع المقيمين"),
    ("feedback", "تقديم الملاحظات والتوجيهات للمقيمين (Feedback)"),
)
RUBRICS = {
    "director": ADMINISTRATIVE + CLINICAL,
    "specialist": CLINICAL,
    "resident": SPECIALIST_FEEDBACK,
    "director_specialist": SPECIALIST_FEEDBACK,
}
ANSWER_CHOICES = (("yes", "نعم"), ("no", "لا"), ("unspecified", "غير محدد"))




