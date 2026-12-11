# Ahmet TV Kumanda

Android uygulaması telefonu standart Bluetooth HID klavye/kumanda olarak kullanmayı dener.

## İlk sürüm
- Bluetooth HID cihaz profili
- Yön tuşları, OK, Geri, Ana ekran ve Menü
- Bağlantı durumu
- GitHub Actions ile debug APK üretimi

## Kullanım
1. Uygulamayı açıp Bluetooth izinlerini verin.
2. Bluetooth kumandayı başlat düğmesine basın.
3. Sunny TV'de Bluetooth Kumanda Bağlayın menüsünü açıp telefon adını seçin.
4. Bağlantı kurulunca ekrandaki tuşları deneyin.

## Uyumluluk
Telefonun Android sürümü Bluetooth HID Device profilini desteklemelidir. Android API desteği, üretici yazılımının bu profili etkinleştirdiğini garanti etmez. TV standart Bluetooth klavye HID eşleşmesini kabul etmelidir. WebOS/Magic Remote özel hareket, işaretçi ve sesli komut özellikleri bu sürümde yoktur. Güç tuşu Bluetooth HID üzerinden garanti edilemez.

Her main dalı gönderiminde GitHub Actions debug APK üretir. Actions sekmesinden son çalışmayı ve APK artifact dosyasını kontrol edin.
