package com.querysentinel.judge;

import java.util.List;

record Verdict(Status status, List<String> reasons, Double timeRatio, Double rowsRatio, boolean planChanged) {
}
