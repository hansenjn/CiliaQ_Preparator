/*
 * CiliaQ Preparator's copy of the Ridge Detection plugin for ImageJ (GNU General Public License, version 2 or later;
 * see the README of this package).
 */
package ciliaQ_Prep_jnh.ij_ridge_detector_steger;

/**
 * CiliaQ-MOD (modification 23): a mutable int, in place of org.apache.commons.lang3.mutable.MutableInt (only what this
 * package uses, with the same behavior: getValue returns the boxed value), so the detector needs no library beyond
 * ImageJ.
 */
public final class MutableInt extends Number {
	private static final long serialVersionUID = 1L;
	private int value;

	public MutableInt() {
	}

	public MutableInt(int value) {
		this.value = value;
	}

	public MutableInt(Number value) {
		this.value = value.intValue();
	}

	public Integer getValue() {
		return value;
	}

	public void setValue(int value) {
		this.value = value;
	}

	public void setValue(Number value) {
		this.value = value.intValue();
	}

	@Override
	public int intValue() {
		return (int) value;
	}

	@Override
	public long longValue() {
		return (long) value;
	}

	@Override
	public float floatValue() {
		return (float) value;
	}

	@Override
	public double doubleValue() {
		return value;
	}

	/** by value, as in commons-lang3 */
	@Override
	public boolean equals(Object o) {
		return o instanceof MutableInt && ((MutableInt) o).value == value;
	}

	@Override
	public int hashCode() {
		return value;
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
