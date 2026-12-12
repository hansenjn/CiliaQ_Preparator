/*
 * CiliaQ Preparator's copy of the Ridge Detection plugin for ImageJ (GNU General Public License, version 2 or later;
 * see the README of this package).
 */
package ciliaQ_Prep_jnh.ij_ridge_detector_steger;

/**
 * CiliaQ-MOD (modification 23): a mutable double, in place of org.apache.commons.lang3.mutable.MutableDouble (only what this
 * package uses, with the same behavior: getValue returns the boxed value), so the detector needs no library beyond
 * ImageJ.
 */
public final class MutableDouble extends Number {
	private static final long serialVersionUID = 1L;
	private double value;

	public MutableDouble() {
	}

	public MutableDouble(double value) {
		this.value = value;
	}

	public MutableDouble(Number value) {
		this.value = value.doubleValue();
	}

	public Double getValue() {
		return value;
	}

	public void setValue(double value) {
		this.value = value;
	}

	public void setValue(Number value) {
		this.value = value.doubleValue();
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
		return o instanceof MutableDouble && Double.doubleToLongBits(((MutableDouble) o).value) == Double.doubleToLongBits(value);
	}

	@Override
	public int hashCode() {
		return Double.hashCode(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
