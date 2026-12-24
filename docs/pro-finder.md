# Pro photo finder

Choose **Pro photo** in the mode strip. **Sample** identifies the bundled standby photograph while the camera is closed. Its framing illustrates the interface. The sample disappears before live capture begins. A grey shutter means the preview is starting or no eligible lens is available.

- **DNG** opens RAW setup. Select a rear lens by its physical focal length and choose DNG alone or JPEG + DNG where available. The dimensions in this sheet describe the RAW file. Close preview before changing the lens or file pairing.
- **Set up RAW capture** leads to Hardware when the phone has no eligible lens. The existing capture checks still apply, including matching rear camera evidence, normal video support and a successful DNG with a matched timestamp. Photo mode stays accessible while RAW is unavailable.
- **Paired sequences** offer a single exposure, HDR fusion, denoise, long exposure, light trails, night blend and focus sweep. HDR requires manual timing and sensitivity. A focus sweep requires adjustable focus. The displayed count means file pairs. Hold steady and use Merge stack in Gallery after the sequence.
- **Grid** toggles thirds in the displayed image. The preference persists separately from the Photo grid. No guide is written into a file. In landscape the shutter follows the left-handed setting.
- The first shutter press requests permission if necessary or opens preview. Wait for the first camera reading. Use the lower dials for ISO, shutter, white balance, focus and exposure compensation. The upper readout reports actual values where available. A mismatch warning takes priority. Manual exposure and focus use the camera limits. WB uses the available sensor modes and native Kelvin when supported.
- In **Focus**, turn on [Face priority](eye-focus.md) when offered. The status line indicates whether the camera supplied a usable eye or face. Manual focus overrides it.
- Press the shutter again to capture. The enabled volume shortcut also works with the live finder and closed sheets. **Gallery** closes the camera and opens local media. Develop a DNG to apply a look to a separate print. A live camera preview can differ from the developed RAW.

## Colour and originals

Tap the three circles to open **Looks**. Photo, Video and Pro photo share the current recipe. The preview uses the camera's processed stream. Wait for the new profile to appear before shooting. A creative look travels with each original as editing instructions. In Gallery choose **Develop** on a DNG or **Edit** on a JPEG, then save a copy. A different RAW development or camera JPEG can change highlights, white balance and texture. Merged stacks have their own processing.

Pro photo prefers a preview size advertised for both the direct display and the GPU texture. If none is available within the preview size limit, the finder labels the lens **Direct preview · Originals only** and disables Looks. If the phone rejects a shared size at runtime, close the finder and enable **Direct preview** in RAW setup. This bypasses live looks and omits the creative recipe for new originals. Switch it off to resume monitoring. For Cinema, open Looks and tap **Use photo colour** to copy only the profile and strength. Check Clean or Bake separately.

## Automatic look copy

Choose **JPEG + DNG → Single** and open **Looks**. **Save look copy** defaults on. The **Extra JPEG** badge means a creative recipe will produce a third file, processed from the paired camera JPEG. Turn the switch off to retain only the two originals and editing instructions. The switch is remembered. Original, Direct preview, DNG only and multi-frame sequences skip the extra file. If processing fails after capture, the originals remain available in Gallery. The camera JPEG may have different tone mapping or sharpening from the processed preview.

## Implementation and checks

[ProCamera](../app/src/main/kotlin/studio/galaxy/discovery/ProCamera.kt) uses the shared mode strip, glass buttons, shutter, sensor readouts, arc ruler and scrollable control sheet. A measured SurfaceView keeps the negotiated aspect and fixed buffer size. Landscape reserves a control rail. The grid follows the fitted view. Returning to standby clears exposure and WB locks, and leaving the session releases the preview through the existing [Camera2 owner](../core/camera/src/main/kotlin/studio/galaxy/camera/ProPhoto.kt). The UI leaves saving and sensor timestamp validation with that owner.

For Compose checks use the `pro-finder` and `pro-setup` test tags, or **RAW setup**, **Manual controls**, **Composition grid**, **Pro photo guide** and **Gallery** by content description. Standby and the no-lens page are available without a camera. On a phone, verify portrait and landscape alignment, live readbacks, DNG orientation, paired image timestamps, lens changes, manual limits, interrupted stacks and return to standby after backgrounding. UI checks do not qualify a lens.
