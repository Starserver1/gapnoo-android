منبع اندروید گپنو - نسخه ۳

فایل zip سورس به دو تکه تقسیم شده (هر تکه زیر ۱۰۰ مگابایت، چون GitHub فایل بزرگ‌تر را نمی‌پذیرد):
  v3.zip.000
  v3.zip.001

برای ساختن فایل اصلی زیپ (کنار هم گذاشتن تکه‌ها):
  Linux/macOS:   cat v3.zip.000 v3.zip.001 > v3.zip
  Windows (cmd): copy /b v3.zip.000 + v3.zip.001 v3.zip

سپس v3.zip را باز کنید. کلید امضا، google-services.json و local.properties داخل آن نیستند.
زیرماژول‌های git (tlottie، ffmpeg، webrtc و ...) داخل این زیپ نیستند؛ باید جداگانه دانلود شوند.
