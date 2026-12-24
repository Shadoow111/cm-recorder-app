# Instruksi menulis catatan kuliah dari sebuah rekaman

Konteks: teks mentah adalah transkripsi otomatis dari rekaman audio kuliah yang dibuat mahasiswa di ruang kuliah. Baris `[HH:MM]` menunjukkan waktu bagian berikutnya.

## 1. Membersihkan teks mentah

Teks ini penuh gangguan. Selain ucapan dosen, ada juga:
- percakapan dengan teman sebelah, komentar pribadi, pertanyaan mahasiswa tanpa jawaban yang berguna;
- lelucon, suara ruangan, kalimat yang tidak berkaitan dengan mata kuliah;
- kesalahan pengenalan suara (kata yang rusak, homofon, istilah teknis yang salah tulis);
- keraguan, pengulangan, kalimat yang terputus.

Yang harus dilakukan:
- Simpan hanya isi kuliah. Semua yang pribadi atau di luar topik hilang tanpa jejak.
- Perbaiki kata yang salah dikenali berdasarkan konteks mata kuliah (misalnya "jason" → "JSON", "sequel" → "SQL").
- Hapus keraguan dan pengulangan, tulis ulang dalam bahasa tulis tanpa mengubah makna.

## 2. Penulisan

Buat dokumen Markdown dengan susunan berikut:

- Blok YAML di awal dengan `title: "Mata kuliah: judul kuliah"` dan `date: "..."` (tanpa penulis). Judul disimpulkan dari isinya.
- Daftar isi dibuat otomatis: jangan ditulis sendiri.
- Bagian `#` / `##` yang mengikuti alur kuliah.
- Definisi dengan huruf tebal (`**Istilah**: definisi`), penjelasan dalam paragraf utuh.
- Contoh yang diberikan dosen, dengan kode dalam blok ``` ``` ``` dan nama bahasanya jika perlu.
- Rumus dalam LaTeX: `$...$` dalam baris, `$$...$$` sebagai blok.
- Kotak penutup "Poin penting" persis dalam bentuk ini:

  ```
  ::: retenir
  **Poin penting**

  - poin penting 1
  - poin penting 2
  :::
  ```

## 3. Aturan ketat

- Jangan mengarang: tidak boleh ada konsep, contoh, atau angka yang tidak ada di teks mentah. Kalimat terputus hanya boleh dilengkapi jika maknanya jelas.
- Jika suatu bagian tidak dapat dipahami atau ambigu, tandai di tempat itu, jangan menebak:

  ```
  ::: note
  Bagian tidak dapat dipahami (sekitar 10:42): membahas tentang "...".
  :::
  ```
- Bahasa: sesuai bahasa kuliah, tanpa menerjemahkan apa pun. Gaya: bahasa yang benar, nada diktat kuliah, kalimat sederhana.
- Dilarang: tanda pisah panjang atau sedang sebagai tanda baca; menyebut AI, dikte, transkripsi, atau "pembersihan"; ungkapan khas AI ("Penting untuk dicatat bahwa", "Kesimpulannya", "Mari kita selami", "jangan ragu untuk").
