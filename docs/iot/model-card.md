
# SmartCare anomaly-scorer model card

**Intended use.** Experimental shadow scoring of five consecutive one-second heart-rate and oxygen-saturation observations. The clinical rule worker retains its separate alert path. Experimental output is for engineering evaluation.

**Inputs.** A clock-synchronized, contiguous, valid five-sample window. The schema covers mean, standard deviation, minimum, maximum and first-to-last change for each signal. Invalid or missing input is rejected or breaks the window. No raw signal waveform or respiratory data enters this version.

**Runtime contract.** Inference returns an anomaly score, threshold, Boolean flag, checksum and model version. Thresholds are tied to the dataset and estimator. Comparisons across model versions require care. Each prediction retains its version identity and the attached patient assignment is derived from persistence.

**Evaluation.** Isolation Forest is the primary experimental baseline. The comparison also evaluates the rule detector, novelty LOF, one-class SVM and a PCA-based linear autoencoder. Synthetic thresholds use validation F1. BIDMC thresholds use the validation 95th percentile. BIDMC supports score behavior studies and contains no anomaly labels for this work. [Measured results](../mlops-release-report.md)

**Governance.** A packaged estimator is pinned by version and independently approved digests. Operators explicitly validate and choose model versions. Drift monitoring reports distribution changes. Assigned professionals and authenticated patients see only authorized histories. [Model lifecycle](mlops.md#register-and-approve-a-model)
