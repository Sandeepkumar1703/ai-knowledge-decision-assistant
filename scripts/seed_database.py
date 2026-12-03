import os
import requests

base = os.getenv("APP_BASE_URL", "http://localhost:8080")

orgs = [
    ("Northfield University", "admin@northfield.example", "password123", "sample_data/northfield"),
    ("CarePlus Health", "admin@careplus.example", "password123", "sample_data/careplus"),
]

for org_name, email, password, folder in orgs:
    registered = requests.post(f"{base}/api/auth/register", json={
        "orgName": org_name, "email": email, "password": password
    }, timeout=30)
    if registered.status_code == 409:
        registered = requests.post(f"{base}/api/auth/login", json={"email": email, "password": password}, timeout=30)
    registered.raise_for_status()
    token = registered.json()["accessToken"]
    headers = {"Authorization": f"Bearer {token}"}
    for filename in os.listdir(folder):
        if filename.lower().endswith(".pdf"):
            with open(os.path.join(folder, filename), "rb") as pdf:
                requests.post(f"{base}/api/documents", headers=headers,
                              files={"file": (filename, pdf, "application/pdf")}, timeout=60)
    assistant = requests.get(f"{base}/api/assistant", headers=headers, timeout=30).json()
    print(f"{org_name}: {base}/a/{assistant['publicToken']}")
