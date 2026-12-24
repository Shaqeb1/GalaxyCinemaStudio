# Galaxy Cinema Studio

**Cinema Explorer · An Android camera for emerging artists**

A first short film might start with a phone, one performer and a window. Cinema Explorer gives emerging filmmakers, photographers and musicians an Android camera for practising focus, exposure and colour choices before their next take.

## Try a first workflow

Frame a still object in changing light. Compare automatic capture with a manual adjustment, then try a focus marker. Keep the original image when exploring a look. RAW and JPEG combinations depend on the device.

## Getting started

Use JDK 21, Android SDK 36 and a physical Android 12 or newer phone. In PowerShell prefix gradlew.bat with .\. On macOS or Linux use `./gradlew` in place of the Windows wrapper.

~~~text
gradlew.bat :core:model:test
gradlew.bat :app:assembleDebug
~~~

Check each lens separately. Model tests cannot establish recording stability, thermal behaviour or RAW support. Keep unsigned or debug builds for testing. Set up your own release signing before distribution.

## Where to look

| Path | What you’ll find |
| --- | --- |
| [app/src](app/src) | Camera interface and controls |
| [core/camera](core/camera) | Sessions and capture pipeline |
| [core/model](core/model) | Calibration, geometry and tests |
| [core/testing](core/testing) | Shared test utilities |

## A useful first contribution

Reproduce a focus issue against a stationary target. Record the Android version, lens class, mode and lighting. Describe what happened between tapping and capture.

See the [contribution guide](CONTRIBUTING.md) for checks and the [security policy](SECURITY.md) for confidential reports.

## License and attribution

Original code is available under the [MIT license](LICENSE). Existing licenses and copyright notices remain in effect. Names, logos, footage and other creative assets require separate permission.

This independent project has no manufacturer endorsement. Personal device reports, sample captures and APKs are excluded.
