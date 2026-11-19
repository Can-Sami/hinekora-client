package dev.hinekora.feature.mining;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TunnelsGuideTest {
	private static final Set<String> KINDS = Set.of("TUNGSTEN", "UMBER", "ONYX GEMSTONE");

	@Test
	void commissionsAreFollowedWhenNothingIsPicked() {
		assertEquals(Set.of("UMBER", "ONYX GEMSTONE"), TunnelsGuide.wanted(TunnelsGuide.COMMISSIONS,
				List.of("Umber Collector", "Onyx Gemstone Collector", "Glacite Walker Slayer"), KINDS));
	}

	@Test
	void aPickedKindIsShownWhateverTheCommissionsSay() {
		assertEquals(Set.of("TUNGSTEN"), TunnelsGuide.wanted("Tungsten", List.of("Umber Collector"), KINDS));
		assertEquals(Set.of("TUNGSTEN"), TunnelsGuide.wanted("Tungsten", List.of(), KINDS));
		assertEquals(Set.of("ONYX GEMSTONE"), TunnelsGuide.wanted("Onyx Gemstone", List.of(), KINDS));
	}

	@Test
	void aPickThatHasNoSpotsShowsNothing() {
		assertEquals(Set.of(), TunnelsGuide.wanted("Diamond", List.of("Umber Collector"), KINDS));
	}
}
