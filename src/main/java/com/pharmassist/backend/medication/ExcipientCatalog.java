package com.pharmassist.backend.medication;

import java.util.List;

/**
 * Shared lookup owned by the medication data domain. An adapter must guarantee stable
 * IDs and validate eligibility in the write transaction. Outages must throw, not return false.
 */
@FunctionalInterface
public interface ExcipientCatalog {
	boolean isSelectable(long excipientId);

	/** Selectable entries with Turkish names. */
	default List<Option> options() {
		throw new IllegalStateException("Excipient options are not available");
	}

	record Option(long excipientId, String name) {}
}
