# Clarity Guard — মুক্তির সঙ্গী

Distraction blocker Android app: app blocker, smart scheduling, keyword/domain
blocker, reels/shorts blocker (Facebook / Instagram / YouTube / TikTok /
Facebook Lite), Telegram content filter, focus lock, PIN app protection,
power-off block, weekly report.

## Features
- **App Blocker** — package name দিয়ে যেকোনো app ব্লক
- **Smart Scheduling** — নির্দিষ্ট সময়ে (যেমন সকাল ৯টা–বিকাল ৫টা) ব্লক
- **Keyword / Domain Blocker** — browser-এ keyword/domain থাকলেই ব্লক
- **Reels / Shorts Blocker** — FB, IG, YouTube, TikTok, FB Lite
- **Telegram Content Filter** — keyword অনুযায়ী
- **Focus Lock** — নির্দিষ্ট মিনিট protection বন্ধ করা যাবে না
- **PIN Protection** — blocklist খালি / power-off block বন্ধ করতে PIN
- **Power Off Block** — power menu এলে ব্লক screen (সীমা নিচে)
- **Weekly Report** — গত ৭ দিনে কতবার ব্লক হয়েছে

## Permissions setup (app খুলে পরপর চালু করো)
1. **Accessibility Service** — Settings → Accessibility → Clarity Guard Protection → ON
   (এটা ছাড়া কোনো ব্লক কাজ করবে না)
2. **Display over other apps** — block screen দেখানোর জন্য
3. **Device Admin** — PIN ছাড়া uninstall আটকাতে
4. **Battery optimization exemption** — background-এ protection যেন বন্ধ না হয়

## GitHub Actions দিয়ে APK build
- এই repo-তে push করলেই (বা Actions tab → "Build Clarity Guard APK" →
  "Run workflow") GitHub নিজে APK build করবে।
- Build শেষ হলে Actions run-এর নিচে **Artifacts** থেকে
  `clarity-guard-debug-apk` download করে phone-এ install করো।
- এটা debug APK — নিজের phone-এ ব্যবহারের জন্য ঠিক আছে, Play Store-এর
  জন্য signed release build লাগবে।

## Local build (Android Studio)
- Project খুললেই Android Studio Gradle sync করবে।
- Command line-এ প্রথমবার একবার `gradle wrapper` চালালে
  `gradle/wrapper/gradle-wrapper.jar` তৈরি হবে, তারপর `./gradlew assembleDebug`।
- `local.properties.example` দেখে নিজের SDK path বসাও (Android Studio নিজেই
  `local.properties` বানিয়ে নেয়)।

## সৎ সীমাবদ্ধতা
- Device Admin / Accessibility দিয়ে hardware power button চেপে ধরে
  force power-off সত্যি আটকানো যায় না — Android সেটা কোনো app-কেই দেয় না।
  Power Off Block system power menu (সাধারণ power off/restart screen) আটকায়।
- Reels/Shorts detection heuristic — app update-এ মাঝে মাঝে মিস হতে পারে।
- Keyword blocker browser-এর visible text/URL পড়ে; সব browser-এ সমান নয়।
