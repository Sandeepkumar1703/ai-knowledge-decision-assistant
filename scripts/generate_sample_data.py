from pathlib import Path
from reportlab.lib.pagesizes import letter
from reportlab.pdfgen import canvas
import json

root = Path(__file__).resolve().parents[1] / "sample_data"
root.mkdir(parents=True, exist_ok=True)

orgs = {
    "Northfield University": [
        ("Scholarship_Rules.pdf", ["Merit Scholarship: applicants must have a GPA of at least 8.0, be in year 1 to 4, and not hold a conflicting full sports scholarship. Renewal requires a GPA of 8.0 and good academic standing."]),
        ("Admissions_Guidelines.pdf", ["Applicants submit a transcript and personal statement. International applicants provide English test scores. Decisions are issued within four weeks."]),
        ("Student_Handbook.pdf", ["Academic appeals are submitted within 30 days. Students may use campus counseling and career services."]),
    ],
    "CarePlus Health": [
        ("Leave_Policy.pdf", ["Employees receive 12 weeks of medical leave. Requests require a healthcare provider form and 30 days notice where possible."]),
        ("Claims_Procedure.pdf", ["Claims require member ID, provider ID, service date, and amount. Submit claims within 180 days of service."]),
        ("Benefits_Overview.pdf", ["The plan covers preventive care, emergency visits, and prescription benefits subject to plan terms."]),
    ],
}

for org, documents in orgs.items():
    folder = root / ("northfield" if "Northfield" in org else "careplus")
    folder.mkdir(parents=True, exist_ok=True)
    for filename, pages in documents:
        pdf = canvas.Canvas(str(folder / filename), pagesize=letter)
        for index, text in enumerate(pages, 1):
            pdf.drawString(72, 740, filename)
            pdf.drawString(72, 710, f"Page {index}")
            y = 680
            for line in text.split(". "):
                pdf.drawString(72, y, line[:95]); y -= 22
            pdf.showPage()
        pdf.save()

questions = {
    "northfield": [
        {"question":"What GPA is required for the merit scholarship?","type":"policy","multi":False},
        {"question":"How do applicants submit an admissions appeal?","type":"procedural","multi":False},
        {"question":"I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?","type":"multi_condition_decision","multi":True},
        {"question":"Compare merit scholarship renewal and initial admission requirements.","type":"comparison","multi":True},
        {"question":"What is the campus mascot?","type":"out_of_scope","multi":False}
    ] + [{"question":f"Northfield direct question {i}","type":"direct_info","multi":False} for i in range(1,6)],
    "careplus": [
        {"question":"How long is medical leave?","type":"policy","multi":False},
        {"question":"What documents are required for a claim?","type":"procedural","multi":False},
        {"question":"I'm a year 2 employee with 8.2 GPA, am I eligible for Northfield's merit scholarship?","type":"multi_condition_decision","multi":True},
        {"question":"Compare emergency visit coverage and preventive care coverage.","type":"comparison","multi":True},
        {"question":"What is Northfield's mascot?","type":"out_of_scope","multi":False}
    ] + [{"question":f"CarePlus direct question {i}","type":"direct_info","multi":False} for i in range(1,6)]
}
(root / "test_questions.json").write_text(json.dumps(questions, indent=2), encoding="utf-8")
