
# SmartCare dataset preparation

The versioned configuration, official source checksums and generated dataset manifest are the dataset record. This workflow uses checksummed manifests as lightweight dataset versioning. Store any generated CSVs on approved, access-controlled storage under the manifest’s dataset version.

```bash
python -m pip install -r iot/mlops/requirements-test.txt
python -m iot.mlops.data_pipeline --config iot/mlops/config/synthetic.json --output iot/mlops/work/synthetic
python -m iot.mlops.acquire_bidmc --output iot/mlops/work/bidmc-source
python -m iot.mlops.data_pipeline --config iot/mlops/config/bidmc.json --bidmc-dir iot/mlops/work/bidmc-source --output iot/mlops/work/bidmc
```

**Synthetic data.** The deterministic simulator starts each session with its own seed and boot ID. The split uses the session as the grouping key and stratifies by scenario. Labels describe scripted physiological boundaries at the window end. Simulator scenario overlap and generated labels limit what this benchmark measures.

**BIDMC 1.0.0.** Acquisition downloads only the 53 numeric CSVs and checks each file against the publisher’s SHA-256 index. The Open Data Commons Attribution License v1.0 applies. Cite Pimentel et al., the BIDMC dataset (DOI 10.13026/C2208R) and PhysioNet when using the data. The workflow uses recording CSV identifiers and will not read the source demographics or identifier mapping. The splitter isolates recordings. For datasets with repeated recordings per subject, use a verified subject grouping before applying this protocol. BIDMC annotations concern respiration and do not provide an anomaly outcome for this model. [PhysioNet dataset and license](https://physionet.org/content/bidmc/1.0.0/)

**Preparation.** Validation requires integral timestamps, numeric or missing measurements, recognized quality codes when present and consistent duplicates. The official BIDMC file for recording 23 contains a sample at −1 seconds. Its exclusion is counted explicitly. A gap, invalid reading or missing signal breaks the feature window. Five consecutive usable one-second samples produce one window, with no imputation. The serving and preparation paths use the same ten-feature schema.

**Manifest.** The dataset version includes the canonical CSV SHA-256, configuration, preprocessing and feature schema versions. The manifest also records the upstream source, schema, seeds, quality counts, split membership, row/window counts and each feature CSV’s SHA-256. Run preparation before training. Compare the manifest to the approved version when retrieving generated data from storage. Keep raw datasets and generated model binaries outside Git.
