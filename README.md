# Vidzy (שם זמני)

אפליקציית אנדרואיד (Kotlin, Jetpack Compose) שיוצרת סרטונים קצרים **בלי אינטרנט**, על ה-NPU של Galaxy S25
(Snapdragon 8 Elite, SM8750), דרך ONNX Runtime עם Qualcomm QNN. הגישה זהה ל-Sculpzy: גרפים מקומפלים מראש
(QNN context binaries) עטופים ב-EPContext .onnx.

שלב 1:
- **Neodragon** (Qualcomm AI Research): טקסט לווידאו, 49 פריימים ב-24fps (2 שניות), טיוטה 320×512 או רגיל 640×1024.
- **מדידת מהירות**: אותו פרומפט ואותו seed, זמן לכל שלב, ריצה קרה מול חמה, חום, סוללה, שיא זיכרון, ייצוא CSV.
  כולל בדיקת NPU קטנה שמובנית באפליקציה ועובדת גם בלי המודל.
- **דוחות ותקלות**: כל ריצה עם ציר שלבים, קריסות ויציאות שאנדרואיד דיווח עליהן, מציג לוג עם סינון וחיפוש,
  מצב בדיקה, ייצוא zip. הכל נשמר רק בטלפון.

עיצוב: השפה של Sculpzy (זכוכית, גלולות, Rubik, RTL), בשחור-לבן בלבד.

## מבנה

```
android/            האפליקציה (com.vidzy.app)
  app/src/main/java/com/vidzy/app/
    engine/         Neodragon, ריצה על ה-NPU (Npu.kt), חבילות מודל (Pack.kt), בדיקת NPU (Canary.kt)
    log/            לוגים, ריצות, קריסות, ייצוא
    ui/             המסכים והעיצוב
  app/src/main/assets/canary/   גרף בדיקה קטן מקומפל ל-SM8750
convert/
  make_pack.py      בונה חבילת מודל מ-context binaries + manifest.json
  make_canary.py    בונה את גרף הבדיקה
  compile_npu.py    קומפילציה ל-NPU (מ-Sculpzy)
docs/               HANDOFF.md, THIRD_PARTY.md
```

## בנייה

```
cd android && ./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest                  # בדיקות + צילומי מסך ב-app/build/screenshots/
```

## המודל

ה-APK לא כולל את Neodragon (כ-8 GB). מתקינים חבילה ממסך "מודלים": הורדה מכתובת, או ייבוא מתיקייה בטלפון.
את החבילה בונים עם `convert/make_pack.py`. ראו docs/HANDOFF.md.

רישיון המשקלות של Neodragon מיועד למחקר: לשימוש פרטי בלבד, לא להפצה בחנות.
