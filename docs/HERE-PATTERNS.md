# Japanese preparation profiles in v0.9.1

## What was observed

The owner supplied **one complete Japanese WeGo request** from a Galaxy S25 Ultra.

> 百五十メートル進んだ後、左折して、再び左車線を通行します。

The distance, turn and repeated lane direction form one instruction. The v0.9 Generic Japanese cue `150メートル先、左折してください。` lacks the lane direction and uses different wording. Its audio must never replace this request.

The HERE profile prepares the observed complete sentence first with **Distances** selected. The Android service subsequently confirmed an immediate turn, a one-kilometre turn and a named-road turn in stationary WeGo simulations. The pack now includes the first two as complete phrases. The WeGo test sound used the existing arrival wording without final punctuation. Other variations are authored locally. Mirroring the direction, changing the distance or selecting a standalone maneuver creates a test or preparation candidate. This gives no evidence that WeGo sends those variants on a particular route. No HERE SDK package, vendor dictionary, simulated route, Routing API response or proprietary voice asset is included.

## Pack sizes

Each cell counts complete sentences + reusable clips for all supported categories. These are preparation candidates. Successful recordings depend on storage, model output and interruptions. Reusable clips may already exist under the same settings.

| Profile | Essential | Common | Extended |
|---|---:|---:|---:|
| Generic Japanese | 73 + 14 | 96 + 33 | 126 + 55 |
| HERE WeGo Japanese | 19 + 13 | 23 + 31 | 31 + 53 |
| OsmAnd Japanese | 11 + 10 | 15 + 24 | 23 + 39 |
| Custom imported instructions | User list | User list | User list |

Generic Japanese retains its v0.9 phrase and clip texts. The HERE and OsmAnd profiles offer **Distances** and **Maneuvers**. The OsmAnd selection uses the existing Japanese parser vocabulary and covers a subset of [its published metric turn formatter](https://github.com/osmandapp/OsmAnd-resources/blob/master/voice/ja/ja_tts.js#L284-L290). It handles a space before `先` and distinguishes exact distances from the [approximate kilometre forms](https://github.com/osmandapp/OsmAnd-resources/blob/master/voice/ja/ja_tts.js#L161-L179). AniTTS does no rounding. Pack selection changes which text to prepare. It does not establish which app sent a request.

## Stationary matching checks

With the same voice, model, speed, pitch, locale and inference settings, enable hybrid navigation and prepare both HERE categories. Review the audio before relying on it. Run the following as separate requests.

| Input | Expected behavior when the corresponding recordings are present |
|---|---|
| The user-reported sentence above | Exact prepared request |
| `１５０ｍ進んだ後，左折して，再び左車線を通行します．` | Same complete prepared wording after number, unit and punctuation recognition |
| `300メートル進んだ後、左折して、再び左車線を通行します。` | A prepared distance and a complete turn-plus-lane clause can be joined if the PCM boundary passes validation |
| `300メートル進んだ後、左折して、再び右車線を通行します。` | Requires the right-lane wording. A cached left-lane recording cannot satisfy it |
| `一点五キロメートル進んだ後、右折します。` | The Common or Extended distance clip and a right turn are eligible |
| `150メートル進んだ後、左折しないでください。` | Unsupported negation. Use only a matching whole utterance or full original synthesis |

Within `進んだ後` cues the parser writes metric quantities in Japanese, matching the observed sentence. It preserves fractional digits, explicit approximation and the unit. It retains the original name and road-number spelling. A connector such as `再び` stays with its action. A longer prepared tail can replace adjacent fixed clips only when the complete suffix text matches. Any named clause remains subject to the existing review rules.

Real route coverage, pronunciation and time to audible output require separate tests. The immediate form keeps `ここで`. In the `…へ左折します` and `…へ右折します` forms, a Japanese road or a bounded Latin-script street name stays with the particle and whole turn. A name from the actual route is deliberately absent. The parser accepts up to six clauses and 256 characters. Unknown wording, malformed numbers, ambiguous names or incomplete instructions fall through to complete speech. Use the private learning page or import known complete instructions for other cues, including unfamiliar exits and junctions.

[Profile catalog](../app/src/main/java/dev/animetts/tts/NavigationCatalog.kt) · [Japanese parser](../app/src/main/java/dev/animetts/tts/NavigationText.kt) · [Regression tests](../app/src/test/java/dev/animetts/tts/HereNavigationTest.kt)
