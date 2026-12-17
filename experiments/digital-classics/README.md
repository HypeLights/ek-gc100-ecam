# Digital Classics and A80 study

Run the Node scripts in this directory. The Android app at the repository root builds independently. Originals, test photographs, downloaded references and generated viewers stay local. The generated HTML can embed photographs.

## A80 response study

The measured profile in calibration/model.json is included. [Calibration notes](calibration/notes.md) describe the method, its limitations and where to obtain the original public targets for a new measurement.

For the study alone, place a local landscape 4:3 GC100 JPEG in frames/0.jpg. Run node calibration/build.cjs and open A80 Study.html in Chrome. The framing and exposure labels assume the original 23 mm equivalent GC100 test exposure at ISO 400 and 1/8 s. The optional old-look comparison also requires looks/room-same-C-2004.jpg from the full experiment.

## Original nine-shot experiment

The folder helper contains the separate com.ecam.classictrial capture app. Run ./helper/build.ps1 from this directory with ECAM_KEYSTORE configured for a local Android debug key. The helper is hardware-specific. Do not start a capture until the GC100 lens is clear and the camera is steady.

For a replay, the original inputs are frames/0.jpg through frames/8.jpg and build/havana.jpg. The daylight reference is credited in [the viewer guide](Read%20me.txt). The verification script checks byte counts for the original session. Update those expected sizes for a new run.

With Node, sharp, Playwright and local Chrome available, run the following in sequence.

~~~powershell
node verify.cjs
node render.cjs
node pack.cjs
node check.cjs
~~~

Open Digital Classics.html locally. The eight creative interpretations are independent of the measured A80 study. The latter uses its own JPEG encoder and model.
