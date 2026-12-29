package net.osmand.util;

import java.util.Arrays;

/** A set of ids that only grows, faster than TLongHashSet for the many ids of a map tile. */
public class LongIdSet {

	private long[] table = new long[64]; // 0 is a free place
	private boolean hasZero;
	private int size;

	private static int place(long id, int mask) {
		long h = id * 0x9E3779B97F4A7C15L;
		return (int) (h >>> 32) & mask;
	}

	/** @return whether the id is new */
	public boolean add(long id) {
		if (id == 0) {
			boolean added = !hasZero;
			hasZero = true;
			return added;
		}
		if (size * 2 >= table.length) {
			grow();
		}
		if (!put(table, id)) {
			return false;
		}
		size++;
		return true;
	}

	private static boolean put(long[] table, long id) {
		int mask = table.length - 1;
		int i = place(id, mask);
		while (table[i] != 0) {
			if (table[i] == id) {
				return false;
			}
			i = (i + 1) & mask;
		}
		table[i] = id;
		return true;
	}

	private void grow() {
		long[] larger = new long[table.length * 2];
		for (long id : table) {
			if (id != 0) {
				put(larger, id);
			}
		}
		table = larger;
	}

	public boolean contains(long id) {
		if (id == 0) {
			return hasZero;
		}
		long[] t = table;
		int mask = t.length - 1;
		int i = place(id, mask);
		while (t[i] != 0) {
			if (t[i] == id) {
				return true;
			}
			i = (i + 1) & mask;
		}
		return false;
	}

	public int size() {
		return size + (hasZero ? 1 : 0);
	}

	public void clear() {
		Arrays.fill(table, 0);
		hasZero = false;
		size = 0;
	}
}
