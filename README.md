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

