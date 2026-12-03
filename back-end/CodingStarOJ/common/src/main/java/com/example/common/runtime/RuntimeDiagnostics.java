package com.example.common.runtime;

import java.util.Map;

/** Implemented by each data owner. Only explicit safe projections belong in these maps. */
public interface RuntimeDiagnostics {
    Map<String, Object> snapshot();
    Map<String, Object> task(String id);
}
