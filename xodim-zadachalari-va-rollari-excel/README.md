# Xodim qatnashgan zadachalar va rollarini Excel'ga chiqarish

Xodimning ism-familiyasi yoki username'i orqali u qatnashgan hamma Jira zadachalarini va har biridagi rolini topadigan ScriptRunner skriptlari. Hammasi faqat o'qiydi va internetga chiqmaydi.

| So'rov | Skript | Qayerda ishlaydi |
| --- | --- | --- |
| Xodim qatnashgan hamma zadachalar va har biridagi roli | `xodim-zadachalari-va-rollari-excel_1-zadachalar-va-rollar.groovy` | Script Console |
| Qatorlar 1000 tadan oshsa, alohida Excel fayllarga bo'lish | `xodim-zadachalari-va-rollari-excel_2-1000-qatordan-oshsa-bolish.groovy` | Script Console |
| Excel'ni bosganda yuklab olish (skachat) | `xodim-zadachalari-va-rollari-excel_3-excel-yuklab-olish-endpoint.groovy` | REST Endpoints |

- **1 va 2:** `EMPLOYEE` qatoriga xodimni yozib, Run bosing. Natija ekranda jadval bo'lib chiqadi. Script Console'da yuklash havolasi ishlamasligi mumkin.
- **3:** Custom endpoint sifatida saqlang, keyin `<Jira manzili>/rest/scriptrunner/latest/custom/xodimZadachalari` manzilini oching. 1000 qatordan oshsa, ZIP ichida alohida Excel fayllar keladi. Haqiqiy Jira'da hali sinalmagan.
