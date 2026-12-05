# Changelog

## 0.4.3 (2026-12-05)

- Translated into every language Project Zomboid ships (29): Arabic, Catalan, Chinese (Simplified and Traditional), Czech, Danish, Dutch, Finnish, French, German, Hungarian, Indonesian, Italian, Japanese, Korean, Norwegian, Polish, Portuguese (Portugal and Brazil), Romanian, Russian, Spanish (Spain, Mexico and Argentina/Chile), Thai, Turkish, Ukrainian, and the game's Strewberrie joke language. Menus, timetables, messages, tooltips and all 119 sandbox option names and descriptions are covered; stop, line and map names stay as they are.
- Line mottos are now translatable (`IGUI_MapToMapBus_Motto_<line>`). The ride screen's pixel font draws Latin letters only, so in Russian, Ukrainian, Chinese, Japanese, Korean and Thai its lettering and motto stay in English; the timetable shows the translated motto.
- Added `tests/test_translations.py`: every language has the same keys and placeholders as English and is UTF-8 without a BOM.

## 0.4.2 (2026-12-03)

- Reduced Springfield zone loading from 88–106 seconds to 1.8 seconds on the same 25-cell Hub PC test fixture.
- Improved timetable and bus news handling, fare settlement, ride-screen localization, and arrival booth placement.
- Fixed the Java build check and made the built JAR readable when the game runs under a different Windows account.
- Documented the Windows dedicated-server installation that resolves Springfield animation checksum errors.
