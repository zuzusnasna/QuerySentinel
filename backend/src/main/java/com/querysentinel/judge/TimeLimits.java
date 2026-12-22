package com.querysentinel.judge;

import com.querysentinel.query.MonitoredQuery;

/** 쿼리마다 정한 시간 기준. 하나라도 정하면 기준 대비 배율 대신 이 값으로 시간을 판정한다. 정하지 않은 쪽은 null */
record TimeLimits(Double warnMs, Double failMs) {

	static final TimeLimits NONE = new TimeLimits(null, null);

	static TimeLimits of(MonitoredQuery query) {
		return new TimeLimits(query.getWarnMs(), query.getFailMs());
	}

	boolean isSet() {
		return warnMs != null || failMs != null;
	}

	Status judge(double ms) {
		if (failMs != null && ms > failMs) {
			return Status.FAIL;
		}
		return warnMs != null && ms > warnMs ? Status.WARN : Status.OK;
	}

}
