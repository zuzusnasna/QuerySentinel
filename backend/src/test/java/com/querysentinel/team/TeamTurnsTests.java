package com.querysentinel.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.ClusterLock.Name;
import com.querysentinel.common.SqlDatabase;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class TeamTurnsTests {

	private final ClusterLock locks = mock();

	private final TeamDatabases databases = mock();

	private final TeamTurns turns = new TeamTurns(locks, databases);

	@Test
	void waitsAgainOnTheNewServerWhenTheConnectionChanged() {
		TeamDatabase old = database("old");
		TeamDatabase next = database("new");
		ClusterLock.Held oldHeld = mock();
		ClusterLock.Held newHeld = mock();
		when(databases.of(2)).thenReturn(old, next);
		when(locks.tryAcquire(eq(Name.SANDBOX), eq("old"), any())).thenReturn(oldHeld);
		when(locks.tryAcquire(eq(Name.SANDBOX), eq("new"), any())).thenReturn(newHeld);

		TeamTurns.Turn turn = turns.tryAcquire(Name.SANDBOX, 2, Duration.ofSeconds(1));

		assertThat(turn.database()).isSameAs(next);
		assertThat(turn.held()).isSameAs(newHeld);
		verify(oldHeld).close();
	}

	private static TeamDatabase database(String serverId) {
		SqlDatabase target = mock();
		when(target.serverId()).thenReturn(serverId);
		return new TeamDatabase(target, "shop", null);
	}

}
