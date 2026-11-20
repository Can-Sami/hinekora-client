package dev.hinekora.agent;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ActionTest {
	@Test
	void readsAReply() {
		Action action = Action.parse("{\"keys\":[\"fwd\",\"attack\"],\"slot\":2,\"yaw\":-3.5,\"pitch\":0.25,\"goal\":[1,65,-3]}");
		assertEquals(Set.of("fwd", "attack"), action.keys());
		assertEquals(2, action.slot());
		assertEquals(-3.5, action.yaw());
		assertEquals(0.25, action.pitch());
		assertEquals("[1,65,-3]", action.goal());
	}

	@Test
	void anIdleReplyLeavesTheSlotAlone() {
		Action action = Action.parse("{\"keys\":[],\"yaw\":0.0,\"pitch\":0.0}");
		assertEquals(Set.of(), action.keys());
		assertEquals(-1, action.slot());
		assertEquals("", action.goal());
	}

	@Test
	void refusesWhatIsNotAnAction() {
		assertThrows(IllegalArgumentException.class, () -> Action.parse("not json"));
		assertThrows(IllegalArgumentException.class, () -> Action.parse("[1,2]"));
		assertThrows(IllegalArgumentException.class, () -> Action.parse("{\"keys\":[]}"));
		assertThrows(IllegalArgumentException.class, () -> Action.parse("{\"keys\":[],\"yaw\":900,\"pitch\":0}"));
		assertThrows(IllegalArgumentException.class, () -> Action.parse("{\"keys\":[],\"yaw\":\"NaN\",\"pitch\":0}"));
		assertThrows(IllegalArgumentException.class, () -> Action.parse("{\"keys\":[],\"yaw\":0,\"pitch\":0,\"slot\":9}"));
	}
}
