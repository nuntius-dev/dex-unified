# Third-party licensing notes

DexAdvanced's original source code is licensed under GPL-3.0-only as described in [README.md](README.md) and [LICENSE](LICENSE). This license grant applies only to material for which the project copyright holder has the necessary rights. It does not replace existing third-party copyright notices or license terms.

## Identified third-party components

| Component | License / terms | Notes |
| --- | --- | --- |
| Gradle Wrapper | Apache-2.0 | Preserve the original notices in `gradlew` and `gradlew.bat` and the wrapper's license terms. |
| Shizuku API | Apache-2.0 | [Upstream license](https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE); also see [DeX Web research notes](dexweb/RESEARCH.md). |
| AndroidX, Jetpack Compose, Kotlin, Kotlin coroutines and Material Components | Generally Apache-2.0 | Refer to the exact dependency artifacts for their notices and any additional terms. |
| UVC Camera library (`org.uvccamera:lib:0.0.13`) | Apache-2.0 (published artifact metadata) | [Maven Central](https://central.sonatype.com/artifact/org.uvccamera/lib/0.0.13). Preserve the upstream and bundled native-component notices; verify their terms for redistributed binaries. |
| InnerDesk (adapted in `:innerdesk`) | AGPL-3.0-or-later | Copyright (C) 2026 Alexandru and the InnerDesk contributors — https://github.com/zanderp/inner-desk @ `cc41ff19d58664493c83dc677b0fc0f8deb3e0dc`. Full license and `NOTICE` preserved verbatim in `innerdesk/LICENSE-AGPL-3.0`, `innerdesk/NOTICE` and bundled in the split's `assets/innerdesk/`. GPL-3.0 §13 permits combined distribution under both licenses. |

The existing [Apache-2.0 license text](dexweb/licenses/Apache-2.0.txt) remains in the repository. The [DeX Web research notes](dexweb/RESEARCH.md) identify other projects consulted for technical research; they retain their own licensing and attribution.

## Binary distribution


Samsung and Samsung DeX are names associated with their respective owners. The project is not an official Samsung product.
