package com.smartcare.api.ingestion;

import com.smartcare.api.persistence.Measurement;
import com.smartcare.api.persistence.SaveResult;

public interface MeasurementStore {

    SaveResult save(Measurement measurement);
}
