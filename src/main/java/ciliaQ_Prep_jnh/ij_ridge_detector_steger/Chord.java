/*
 * #%L
 * Ridge Detection plugin for ImageJ
 * %%
 * Copyright (C) 2014 - 2015 Thorsten Wagner (ImageJ java plugin), 1996-1998 Carsten Steger (original C code), 1999 R. Balasubramanian (detect lines code to incorporate within GRASP)
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 2 of the
 * License, or (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-2.0.html>.
 * #L%
 */
package ciliaQ_Prep_jnh.ij_ridge_detector_steger;

/**
 * The Class Chord.
 */
public class Chord {
	/*	CiliaQ-MOD (modification 22): r, cb and ce switched from short to int.
	 *	Before CiliaQ-MOD: short, which wrapped on a plane more than
	 *	32768 px wide or high (see Crossref). */
	
	/** The r. */
	int r; /* row coordinate of the chord */

	/** The cb. */
	int cb; /* column coordinate of the start of the chord */

	/** The ce. */
	int ce; /* column coordinate of the end of the chord */
}
