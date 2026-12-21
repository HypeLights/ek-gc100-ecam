# Canon A80 output study

The viewer estimates the output of one camera from a processed JPEG. Nothing was installed on the GC100 for this study.

## What was measured

Four A80 files have the same baseline JPEG frame parameters, quantization and Huffman tables. The encoder uses the extracted tables for actual DCT coding. It does not write Canon EXIF identification. Sampling is 2×1 for Y and 1×1 each for Cb and Cr. A 23/38 center crop approximates the wide end of the A80 for the GC100 test image. This cannot reproduce the optics or depth of field.

The 24 color means come from 75 × 75 central samples on the photographed chart. Nominal inputs were converted from pre-2014 X-Rite D50 Lab to sRGB. An eleven-term polynomial with ridge regularization predicts the per-channel difference. Black and white endpoint anchors constrain extrapolation. Across 24 leave-one-out fits, pooled per-channel RGB RMSE was 10.21 levels versus 13.86 for unmodified nominal colors. The chart and lighting conditions are part of the fit. This diagnostic cannot validate independent photographs.

The center edge of the resolution target gives 1.22 px from 10% to 90%, using 439 rows and eight bins per pixel. A symmetric separable kernel estimated from that edge approximates detail response. Source blur remains, so final edge widths can differ.

Gray patches give a high-frequency luma estimate at six levels. The software adds a deterministic residual when flatter input blocks have less high-frequency energy. This approximates texture from one exposure. It cannot recover CCD readout, noise across ISO settings, clipped channels or Samsung processing before the original JPEG.

The missing calibration is an identically illuminated GC100 chart exposure. The fit assumes nominal sRGB input. Paired captures in daylight and artificial light at several exposures would help measure the source response. Independent photographs from both cameras are needed to judge fidelity.

## Reproduce

From Digital Classics, run node calibration/measure.cjs, node calibration/build.cjs and node calibration/test.cjs in order. These require Node, sharp, Playwright and local Chrome. Test exports are in the Digital Classics folder. The test compares SOF0, DQT and DHT payloads with the chart original and decodes each JPEG.

## Reference files

[Canon specifications](https://global.canon/en/c-museum/product/dcc490.html) · [Imaging Resource review](https://www.imaging-resource.com/cameras/canon-powershot-a80-digital-camera-review-information-specifications/)

- [db.jpg — color chart](https://media.imaging-resource.com/legacy/PRODS/A80/FULLRES/A80DBAWB.JPG)
- [res.jpg — resolution](https://media.imaging-resource.com/legacy/PRODS/A80/FULLRES/A80RESWLF.JPG)
- [ca1.jpg — indoor](https://media.imaging-resource.com/legacy/PRODS/A80/FULLRES/A80INTP2.JPG)
- [house.jpg — outdoor](https://media.imaging-resource.com/legacy/PRODS/A80/FULLRES/A80HMWB.JPG)
- [chart.txt — X-Rite pre-2014 nominal data](https://babelcolor.com/index_htm_files/ColorChecker24_Before_Nov2014.txt)
