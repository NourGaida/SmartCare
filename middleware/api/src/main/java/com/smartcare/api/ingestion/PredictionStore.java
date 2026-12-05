package com.smartcare.api.ingestion;

import com.smartcare.api.persistence.MlPrediction;
import com.smartcare.api.persistence.SaveResult;

/** Persistence boundary for experimental ML predictions. */
public interface PredictionStore {

    SaveResult save(MlPrediction prediction);
}
