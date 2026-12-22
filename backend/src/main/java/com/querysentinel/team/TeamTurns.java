package com.querysentinel.team;

import com.querysentinel.common.ClusterLock;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** 같은 DB 서버를 쓰는 작업만 차례로 돌게 한다. 서버가 다른 팀은 서로 기다리지 않는다. */
@Component
public class TeamTurns {

	/** 차례와, 그동안 쓸 DB. 닫으면 다음 작업의 차례가 된다. */
	public record Turn(TeamDatabase database, ClusterLock.Held held) implements AutoCloseable {

		@Override
		public void close() {
			held.close();
		}

	}

	private final ClusterLock locks;

	private final TeamDatabases databases;

	TeamTurns(ClusterLock locks, TeamDatabases databases) {
		this.locks = locks;
		this.databases = databases;
	}

	/** 기다리는 동안 팀의 연결이 바뀌었으면 새 서버에서 다시 차례를 기다린다. @return 그동안 차례가 오지 않으면 null */
	public Turn tryAcquire(ClusterLock.Name name, long teamId, Duration wait) {
		long deadline = System.nanoTime() + wait.toNanos();
		while (true) {
			TeamDatabase database = databases.of(teamId);
			Duration left = Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
			ClusterLock.Held held = locks.tryAcquire(name, database.target().serverId(), left);
			if (held == null) {
				return null;
			}
			boolean kept = false;
			try {
				kept = databases.of(teamId) == database;
				if (kept) {
					return new Turn(database, held);
				}
			}
			finally {
				if (!kept) {
					held.close();
				}
			}
		}
	}

}
