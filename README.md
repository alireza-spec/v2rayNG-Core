<div align="center">

# SilcoNG

**Persian-first Android VPN client — light, fast, smooth**

[![Latest release](https://img.shields.io/github/v/release/alireza-spec/v2rayNG-Core?style=for-the-badge&label=Latest%20release&color=111111)](https://github.com/alireza-spec/v2rayNG-Core/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/alireza-spec/v2rayNG-Core/total?style=for-the-badge&label=Downloads&color=2ECC71)](https://github.com/alireza-spec/v2rayNG-Core/releases)
[![Telegram](https://img.shields.io/badge/Telegram-V2rayAG-2CA5E0?style=for-the-badge&logo=telegram&logoColor=white)](https://t.me/V2rayAG)
[![License](https://img.shields.io/github/license/alireza-spec/v2rayNG-Core?style=for-the-badge&color=555555)](LICENSE)

**[⬇ Download APK](https://github.com/alireza-spec/v2rayNG-Core/releases/latest) · [All releases](https://github.com/alireza-spec/v2rayNG-Core/releases) · [Telegram channel](https://t.me/V2rayAG)**

</div>


**[English](#silcong-english) · [فارسی](#silcong-فارسی)**

---

# SilcoNG (English)

SilcoNG is a Persian-first Android VPN client based on v2rayNG, with its own dedicated sections. Light, fast and smooth, even on weak phones.

## What's new in v1.1.8

Emergency is encrypted end to end: the public repo carries only ciphertext, fresh subscriptions numbered from 43, plaintext files removed. Plain VLESS on ws/domain really connects (ping and connect use the same transform, no more false green), Emergency suffixes restored from subscription grouping, EOF gets a fast retry. Light and smooth as before.

## What's new in v1.1.7

Emergency wipe fixed for real: a sync can never delete the Emergency configs it just imported. Suffix-less configs are kept, never removed; the suffix is attached only when exactly one subscription is missing, never guessed; duplicate cleanup can never empty the group. Emergency updates and adds cleanly, every config with its own (SilcoNG Emergency N) suffix. Light and smooth as before.

## What's new in v1.1.6

Emergency cleaned for real: duplicates and suffix-less copies removed, every Emergency config carries its own (SilcoNG Emergency N) suffix, missing subs come only from the mother file. Plain VLESS on ws/domain connects. Manual connect proof is parallel and fails fast. Kill Switch really blocks traffic on any drop while on (off by default). Main button respects the selected mode. Test start auto-scrolls to the top of the subscription (Emergency and Chain too) and stays there until the test ends, unless you scroll yourself. Widget, notifications, themes, TV settings, share/import (VMess/Shadowsocks/Hysteria2/Clash), backup validation and many audit fixes. Light and smooth as before.

## What's new in v1.1.5

Bug-fix release after a deep audit of cores, sections, settings and tools. Fixed: changing connection mode now stops the old tunnel and Smart/WARP/Psiphon auto-connect after Save (Default stays manual); Emergency duplicates cleaned (mother-file copies no longer inflate the list); Smart connects in seconds (no full sync/test first, distinct candidates, shorter proof); pre-connect really warms DNS/TLS/core for every mode; a broken config can no longer leak traffic direct; broken chain hops are rejected instead of silently dropped; Trojan/Hysteria2 without TLS, Fragment on UDP, CDN without SNI, Fast DNS truly parallel, empty per-app loop; Psiphon/WARP tunnel and notification races; scanner, DNS Hunter, converters, backup/restore, QR and subscription fixes; settings toggles verified. Light and smooth as before.

## What's new in v1.1.4

Bug-fix release after a full audit. Fixed: crash during Emergency update / ping test, bottom connection bar back to classic (flag, ping, country, IP; hold 1.5s only for live speed), chain share with Emergency targets, widget Connecting/flag/live ping correctness, single correct-mode notification, manual stop from notification/widget/QS no longer revives, widget/QS/boot respect the chosen mode, kill switch on core-start failure, ping concurrency truly limited (light with 1,000 configs), light test no longer marks WireGuard/MASQUE dead, chained configs ping through their chain, scanner validation and exit-only endpoint swap, chain import crash-safety and delete-to-Alone everywhere, Emergency dedupe/registry safety, subscription bulk update/delete correctness, settings search to the exact row, true named themes, and many smaller fixes. Light and smooth as before.

## What's new in v1.1.3

- **Smart mode, subscription by subscription**: Smart tests one subscription at a time (test, sort, connect); a dead subscription moves to the next one, Psiphon and WARP stay last.
- **Plain VLESS without TLS works** (default on, can be turned off in Settings): configs other clients connect to now connect here too.
- **Kill switch** (Settings, off by default): blocks traffic if the tunnel drops unexpectedly; manual disconnect always releases it.
- **Keep-alive** (on by default, toggle in Settings): a light in-tunnel check keeps the connection warm, never disconnects it.
- **Fast DNS** (off by default): faster DNS with fallback when enabled; off means nothing changes.
- **Auto-retry connect** and **prefer least-disconnect configs** (both off by default, in Settings).
- **Disconnect memory** (on by default): remembers which config dropped on which network and ranks it lower next time, silently.
- **Pre-connect** (on by default): warms up the best config, Psiphon and WARP in the background while the app is open, so connecting is faster.
- **Speed test on the connection bar**: hold the bottom bar for 1.5 seconds to see live download/upload speed in the same bar; the result stays until you leave the app or tap elsewhere. The bar itself is unchanged by default.
- **IP scanner**: scan clean IPs for WireGuard (real handshake check), MASQUE and a custom port, next to the clean-IP scanner; tap a result to apply or copy it.
- **Share a config with its chain**: the share icon in the config editor copies one `silcong://c/` link; whoever imports it gets both configs, already chained. Deleting a chain target turns the config back to Alone automatically.
- **masque:// link import**, including bare links without parameters.
- **Live widget ping** with the correct flag in every mode; ping re-measures without disconnecting.
- **Ping is light again**: the heavy real-ping path was reverted; test concurrency is a Settings dropdown (4/8/16/24/32/64, default 8).
- **Auto-scroll to top** after ping/sort in every section, Emergency duplicate cleanup, one correct notification for the active mode, and the subscription panel follows the app language.

## Connection

- **One-tap auto connect**: the best server is picked by real ping and connected; no fake ping, real traffic is measured.
- **Psiphon**: wild mode with automatic attempts and an automatic second sweep.
- **WARP**: separate Cloudflare WARP connection (Aether / MASQUE engine), stable and persistent.
- **Chain**: any config can connect after another config, e.g. Proton WireGuard after a VLESS for a clean exit IP. The Chain list shows live coloured pings and re-sorts instantly.
- **CDN Fronting** with real front hosts and clean-IP scanning.
- **Fake SNI and Fragment** in the config form TLS section.

## Servers and subscriptions

- **Silco Emergency**: ready emergency subscription, only new configs are added, no duplicates. Updating never deletes existing configs; with nothing new, a small "No new configs" notice appears and fades.
- **Live sort**: as each config gets its ping it climbs to its place at once with a fast, clean animation; best on top, dead at the bottom. Every case: Emergency, new subscriptions, single configs, manual and auto tests. The list jumps to the top on the first green ping.
- **Pin Config(s)** at the top of each subscription; sort and imports never move them.
- **Move to…**: move selected configs to another or a new numbered subscription.
- **Favourites** virtual subscription for starred configs.
- **Exclusive silcong:// link**: share a subscription as one short link, imported into its own subscription with auto ping and sort.
- Delete and export subscriptions, multi-select by long press, Select All.
- **Download as File** for WireGuard: standard `.conf` export.
- WireGuard and OpenVPN converters.
- Returning to the app while connected lands on the connected config's tab and row; Psiphon and WARP on the Default page.

## Tools

- Network Checker: real IP and location with clean-IP detection, Domain Checker, DNS Hunter, ECH fetcher, WARP Scout.
- Real DNS Scanner, QR tools separate from Base64 with download and decode.
- Speed test, manual ping, logs with file export.
- LAN sharing, custom routing with Iran preset, reversible Shecan DNS.
- Per-app proxy with clipboard export and import.

## Look and experience

- **Home-screen widget** in all three sizes: status, flag and location, real ping, connect and disconnect button; tapping the card opens the app.
- Persian by default, 13 full languages, per-section settings search and reset.
- Glass look, glass buttons, sharp S logo, dedicated notification.

## Download

Get the latest build from this repository's Releases (`arm64-v8a` for most phones). Updates install over the previous version and keep your configs.

## Credit and license

SilcoNG is based on v2rayNG by 2dust and is released under GPL-3.0. The WARP engine is Aether by CluvexStudio (AGPL-3.0). See `LICENSE` for the full text.

---

# SilcoNG (فارسی)
SilcoNG کلاینت VPN اندروید فارسی‌محور است؛ بر پایه v2rayNG ساخته شده و بخش‌های اختصاصی خودش را دارد. سبک، سریع و روان، حتی روی گوشی‌های ضعیف.

## تازه‌های نسخه 1.1.8

Emergency رمزنگاری‌شده شد: ریپوی عمومی فقط متن رمز داره، سابای تازه از شماره ۴۳، فایلای خام حذف شدن. Plain روی ws و دامنه واقعاً وصل می‌شه (پینگ و اتصال یکی شدن، سبز دروغین نیست)، پسوند Emergency برگشت، EOF سریع دوباره تلاش می‌کنه. سبک و روان مثل قبل.

## تازه‌های نسخه 1.1.7

پاک‌شدن Emergency واقعاً درست شد: سینک دیگه کانفیگایی که خودش آورده رو پاک نمی‌کنه. بی‌پسوند نگه داشته می‌شه، حذف نمی‌شه؛ پسوند فقط وقتی دقیقاً یه ساب گمشده باشه می‌خوره، حدس نمی‌زنه؛ پاک‌سازی تکراری هیچ‌وقت گروه رو خالی نمی‌کنه. Emergency تمیز آپدیت و اضافه می‌شه، همه با پسوند خودشون. سبک و روان مثل قبل.

## تازه‌های نسخه 1.1.6

Emergency واقعاً تمیز شد: تکراری و بی‌پسوند پاک، همه پسوند خودشون رو دارن، ساب گمشده فقط از فایل مادر میاد. Plain روی ws و دامنه وصل می‌شه. کانکت دستی سریع و موازی شد. Kill Switch روشن باشه هر قطعی اینترنت رو بلاک می‌کنه، دیفالت خاموش. دکمه اصلی حالت رو رعایت می‌کنه. شروع تست صفحه رو می‌بره بالای ساب و ثابت می‌مونه، Emergency و Chain هم، مگه خودت اسکرول کنی. ویجت، نوتیف، تم، تنظیمات TV، اشتراک و ایمپورت، بکاپ و کلی اصلاح. سبک و روان مثل قبل.

## تازه‌های نسخه 1.1.5

نسخه رفع باگ بعد ممیزی عمیق هسته‌ها و بخش‌ها و تنظیمات و ابزارها. درست شد: تعویض حالت اتصال قبلی را قطع می‌کند و اسمارت و وارپ و سایفون بعد سیو خودشان وصل می‌شوند (دیفالت دستی می‌ماند)؛ تکراری‌های Emergency تمیز شد؛ Smart در چند ثانیه وصل می‌شود؛ پیش‌اتصال برای همه حالت‌ها واقعاً گرم می‌کند؛ کانفیگ خراب دیگر ترافیک را مستقیم نشت نمی‌دهد؛ هاپ خراب زنجیره رد می‌شود؛ Trojan و Hysteria2 بدون TLS، Fragment روی UDP، CDN بدون SNI، DNS سریع واقعاً موازی، لوپ per-app خالی؛ رقابت‌های تونل و نوتیفیکیشن سایفون و وارپ؛ اصلاح اسکنر و DNS Hunter و مبدل‌ها و بکاپ و QR و اشتراک؛ تاگل‌های تنظیمات بررسی شد. سبک و روان مثل قبل.

## تازه‌های نسخه 1.1.4

نسخه رفع باگ بعد ممیزی کامل. درست شد: کرش موقع آپدیت Emergency و تست پینگ، کادر پایین برگشت به حالت کلاسیک (پرچم، پینگ، کشور، آی‌پی؛ نگه داشتن فقط واسه سرعت زنده)، اشتراک زنجیره با هدف Emergency، درستی ویجت و پرچم و پینگ زنده، یک نوتیفیکیشن درست، قطع دستی از نوتیفیکیشن و ویجت دیگه وصل نمی‌شه، ویجت و بوت حالت انتخابی رو رعایت می‌کنن، Kill Switch موقع خطای شروع، محدودیت واقعی تست همزمان و سبکی با هزار کانفیگ، تست سبک دیگه وایرگارد و مسک رو مرده نمی‌زنه، پینگ زنجیره‌ای از تو زنجیره، اعتبارسنجی اسکنر، امنیت ایمپورت زنجیره و Alone شدن بعد حذف، امنیت Emergency، درستی آپدیت و حذف دسته‌ای ساب، جست‌وجوی تنظیمات تا خود ردیف، تم‌های واقعی و کلی اصلاح کوچیک. سبک و روان مثل قبل.

## تازه‌های نسخه 1.1.3

- **حالت Smart ساب‌به‌ساب**: Smart ساب‌ها را یکی‌یکی تست می‌گیرد (تست، سورت، اتصال)؛ ساب قطع باشد می‌رود ساب بعدی، Psiphon و WARP آخر می‌مانند.
- **کانفیگ VLESS بدون TLS کار می‌کند** (پیش‌فرض روشن، در تنظیمات قابل خاموش کردن): کانفیگ‌هایی که بقیه کلاینت‌ها وصل می‌شوند اینجا هم وصل می‌شوند.
- **Kill Switch** (در تنظیمات، پیش‌فرض خاموش): اگر تونل ناگهانی قطع شود ترافیک را می‌بندد؛ قطع دستی همیشه آزادش می‌کند.
- **گرم نگه داشتن اتصال** (پیش‌فرض روشن، گزینه در تنظیمات): چک سبک داخل تونل اتصال را گرم نگه می‌دارد و هیچ‌وقت قطعش نمی‌کند.
- **DNS سریع** (پیش‌فرض خاموش): وقتی روشن شود DNS سریع‌تر با جایگزین؛ خاموش یعنی هیچ تغییری نیست.
- **تلاش دوباره خودکار برای اتصال** و **ترجیح کانفیگ‌های کم‌قطع‌تر** (هر دو پیش‌فرض خاموش، در تنظیمات).
- **حافظه قطعی** (پیش‌فرض روشن): یادش می‌ماند کدام کانفیگ روی کدام شبکه قطع شده و دفعه بعد پایین‌ترش می‌آورد، بی‌سروصدا.
- **پیش‌اتصال** (پیش‌فرض روشن): بهترین کانفیگ، Psiphon و WARP را وقتی اپ باز است در پس‌زمینه گرم می‌کند تا اتصال سریع‌تر شود.
- **تست سرعت روی کادر اتصال**: کادر پایین را ۱.۵ ثانیه نگه دارید تا سرعت زنده دانلود و آپلود در همان کادر بیاید؛ نتیجه می‌ماند تا از اپ خارج شوید یا جای دیگری ضربه بزنید. خود کادر در حالت عادی مثل قبل است.
- **اسکنر آی‌پی**: اسکن آی‌پی تمیز برای WireGuard (با چک هندشیک واقعی)، MASQUE و پورت دلخواه، کنار اسکنر آی‌پی تمیز؛ روی نتیجه بزنید تا اعمال یا کپی شود.
- **اشتراک کانفیگ با زنجیره‌اش**: آیکن اشتراک در صفحه ویرایش کانفیگ یک لینک `silcong://c/` کپی می‌کند؛ هرکس ایمپورتش کند هر دو کانفیگ را زنجیره‌شده می‌گیرد. حذف مقصد زنجیره، کانفیگ را خودکار Alone می‌کند.
- **ایمپورت لینک masque://**، حتی لینک ساده بدون پارامتر.
- **پینگ زنده ویجت** با پرچم درست در همه حالت‌ها؛ پینگ بدون قطع اتصال دوباره سنجیده می‌شود.
- **پینگ دوباره سبک شد**: مسیر سنگین پینگ برگشت؛ تعداد تست همزمان در تنظیمات قابل انتخاب است (۴/۸/۱۶/۲۴/۳۲/۶۴، پیش‌فرض ۸).
- **اسکرول خودکار به بالا** بعد از پینگ و سورت در همه بخش‌ها، پاک‌سازی تکراری‌های Emergency، یک نوتیفیکیشن درست برای حالت فعال، و پنل ساب هم‌زبان با زبان اپ.

## اتصال

- **اتصال خودکار یک‌کلیکی**: بهترین سرور با پینگ واقعی انتخاب و وصل می‌شود؛ پینگ جعلی نیست، ترافیک واقعی سنجیده می‌شود.
- **Psiphon**: حالت وحشی با تلاش‌های خودکار و دور دوم خودکار، بدون دست‌کاری کاربر وصل می‌شود.
- **WARP**: اتصال جدا با WARP کلادفلر (موتور Aether / MASQUE)، پایدار و ماندگار.
- **Chain**: هر کانفیگ می‌تواند بعد از یک کانفیگ دیگر وصل شود؛ مثلاً WireGuard پروتون بعد از یک VLESS، خروجی آی‌پی کشور مقصد. لیست Chain پینگ زنده رنگی دارد و لحظه‌ای مرتب می‌شود.
- **CDN Fronting**: فرانتینگ با هاست‌های واقعی و اسکن آی‌پی تمیز.
- **Fake SNI و Fragment** در بخش TLS فرم کانفیگ.

## سرورها و ساب‌ها

- **Silco Emergency**: ساب اضطراری آماده، فقط کانفیگ‌های جدید اضافه می‌شوند، بدون تکراری. آپدیت هیچ‌وقت کانفیگ‌های قبلی را حذف نمی‌کند؛ چیزی جدید نباشد فقط نوتیف «کانفیگ جدیدی نیست» می‌آید.
- **سورت لحظه‌ای**: هر کانفیگ پینگ بگیرد همان لحظه با انیمیشن سریع و تمیز می‌آید سر جایش؛ بهترین بالا، مرده ته لیست. برای همه حالت‌ها: اضطراری، ساب جدید، کانفیگ تکی، تست دستی و خودکار. با اولین پینگ سبز لیست خودکار می‌آید بالا.
- **Pin Config(s)**: پین کردن کانفیگ‌ها بالای هر ساب؛ سورت و ایمپورت جایشان را عوض نمی‌کند.
- **Move to…**: انتقال کانفیگ‌های انتخاب‌شده به ساب دیگر یا ساب جدید شماره‌دار.
- **Favourites**: ساب مجازی ستاره‌دارها.
- **لینک اختصاصی silcong://**: اشتراک ساب با یک لینک کوتاه، ایمپورت در ساب جدا با پینگ و سورت خودکار.
- حذف و خروجی گرفتن از ساب‌ها، انتخاب چندتایی با نگه‌داشتن، Select All.
- **Download as File** برای WireGuard: خروجی فایل استاندارد `.conf`.
- مبدل WireGuard و OpenVPN به کانفیگ قابل ایمپورت.
- برگشتن به اپ هنگام اتصال، مستقیم روی تب و ردیف کانفیگ متصل؛ Psiphon و WARP روی صفحه Default.

## ابزارها

- Network Checker: آی‌پی و لوکیشن واقعی با تشخیص آی‌پی تمیز، Domain Checker، DNS Hunter، ECH fetcher، WARP Scout.
- DNS Scanner واقعی، ابزار QR جدا از Base64 با دانلود و دیکد.
- تست سرعت، پینگ دستی، لاگ با خروجی فایل.
- اشتراک‌گذاری LAN، روتینگ سفارشی و پریست ایران، DNS شکن برگشت‌پذیر.
- پروکسی هر اپ با خروجی و ورودی کلیپ‌بورد.

## ظاهر و تجربه

- **ویجت هوم‌اسکرین** هر سه سایز: وضعیت، پرچم و لوکیشن، پینگ واقعی، دکمه اتصال و قطع؛ کلیک روی کارت اپ را باز می‌کند.
- فارسی پیش‌فرض، ۱۳ زبان کامل، جستجو و ریست تنظیمات در هر بخش.
- ظاهر شیشه‌ای، دکمه‌های شیشه‌ای، لوگوی S تیز، نوتیفیکیشن اختصاصی.

## دانلود

آخرین نسخه از بخش Releases همین ریپو قابل دانلود است. برای بیشتر گوشی‌ها نسخه `arm64-v8a` مناسب است. آپدیت روی نسخه قبلی نصب می‌شود و کانفیگ‌ها می‌مانند.

## اعتبار و لایسنس

SilcoNG بر پایه v2rayNG ساخته 2dust است و تحت مجوز GPL-3.0 منتشر می‌شود. موتور WARP از Aether ساخته CluvexStudio است (AGPL-3.0). متن کامل لایسنس در فایل `LICENSE` است.

