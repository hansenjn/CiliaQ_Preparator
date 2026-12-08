package ciliaQ_Prep_jnh.ridge_detection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ciliaQ_Prep_jnh.ProgressReporter;
import ciliaQ_Prep_jnh.ij_ridge_detector_steger.Line;
import ciliaQ_Prep_jnh.ij_ridge_detector_steger.LineDetector;
import ciliaQ_Prep_jnh.ij_ridge_detector_steger.Lines;
import ciliaQ_Prep_jnh.ij_ridge_detector_steger.OverlapOption;

import ij.ImagePlus;
import ij.ImageStack;
import ij.CompositeImage;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;
import ij.process.ShortProcessor;

/**
 * CiliaQ Preparator - RIDGE DETECTION segmentation (Steger line detector), producing a LABEL image.
 *
 * Detects filamentous structures and writes one integer label per object into the output channel, so
 * that touching filaments can later be told apart (0 = background, 1..N = objects). All of the detection,
 * z-linking and label bookkeeping lives here; CiliaQPrepMain only calls detect(...) and then writes the
 * result, keeping the change to the main plugin small.
 *
 * HOW IT WORKS.
 *  1. DETECTION IS 2D, PER PLANE. The Steger detector operates on a single image, so each z-slice is
 *     detected independently. The Gaussian sigma and the upper/lower thresholds are derived ONCE from
 *     stack-wide statistics (in RidgeSettings) and reused for every plane - deriving them per slice
 *     makes the line count swing wildly from plane to plane, which is threshold inconsistency rather
 *     than real structure and makes z-linking impossible.
 *  2. THE Z METHOD (RidgeSettings.zMethod). Classic 2D (below, and every single-plane image)
 *     paints every plane a line is found in and joins lines of adjacent planes that share pixels (union-find,
 *     largest overlap first; the overlap is NOT dilated, dilation raises the over-fusion). "2D in-focus
 *     plane" and "3D" keep each detection only in its in-focus plane and join it to its 3D neighbours; 3D
 *     also pairs the branches of crossings across planes (RidgeZ).
 *  3. CLEAN-UP RULES (RidgeCleanup). Per plane, lines that belong to different filaments -
 *     a line of at least 2 widths ending on another's side, two lines traced through one crossing, optionally
 *     lines running side by side or the arms of a kink - are kept apart: they are never joined into one object.
 *     The minimum length applies to the finished object (its distinct xy positions in classic), so the
 *     short in-focus pieces of a tilted filament are not lost; Steger keeps pieces down to 2 px per plane.
 *  4. CONSECUTIVE LABELS. Final labels are consecutive positive integers from 1, numbered from the
 *     voxels actually painted (not from line indices - a line fully covered by an earlier line keeps an
 *     id but no pixels). Labels wrap at 2^24, above which float32 can no longer hold consecutive
 *     integers exactly; a wrap is reported rather than silently producing duplicate ids.
 *
 * SAFETY CAP. A plane that yields far more lines than pixels is not detecting filaments but tracing
 * noise, and can exhaust the heap. LINE_CAP_DIVISOR bounds the number of lines per plane and aborts the
 * channel with an explanatory message, anchored on that failure mode rather than on a noise statistic
 * (which is zero on background-free images and so would never fire when needed).
 *
 * OUTPUT BIT DEPTH. Detection writes into a scratch array first; only once the object count is known
 * does the caller promote the output image to the smallest bit depth that holds the labels exactly (see
 * requiredBitDepth and promoteKeepingValues). A Glasbey LUT is applied for legibility (applyGlasbeyLut).
 *
 * STEGER LINE DETECTOR
 * This technique bases on
 *  
 * > Steger, C., 1998. An unbiased detector of curvilinear structures.
 * IEEE Transactions on Pattern Analysis and Machine Intelligence, 20(2), pp.113–125.
 * 
 * and uses a corrected copy of ImageJ's implementation (https://imagej.net/plugins/ridge-detection),
 * vendored in ciliaQ_Prep_jnh.ij_ridge_detector_steger - its README lists what was changed and why.
 *
 * Added in v0.2.1.
 *
 * @author Jan N. Hansen
 */
public class RidgeSegmenter {

	/** float32 represents consecutive integers exactly only up to 2^24. */
	public static final int MAX_LABEL = 16777216;

	/**
	 * Hard safety cap on detected lines per plane, as a fraction of the pixel count.
	 *
	 * The MAD-based guard in RidgeSettings.rejectionReason() is not enough: MAD is 0 on background-free
	 * data, so that noise-anchored guard never fires exactly where it is needed, and the detector can
	 * produce enough Line objects to exhaust the heap.
	 *
	 * This cap is anchored on the failure mode itself rather than on a noise proxy: a plane that yields
	 * more lines than one per LINE_CAP_DIVISOR pixels is not detecting filaments.
	 */
	public static final int LINE_CAP_DIVISOR = 40;

	/** Result of a detection pass: per-plane label arrays plus how many distinct objects were found. */
	public static class Result {
		public final int[][] labels;	// [slice][y*width + x], 0 = background
		public final int nObjects;
		public final int nLinesTotal;
		public final int width, height, nSlices;
		public final boolean wrapped;
		public int failedPlanes;	// Planes on which the detector failed; they count as empty, and the report says how many
		
		Result(int[][] labels, int nObjects, int nLinesTotal, int w, int h, int d, boolean wrapped) {
			this.labels = labels; this.nObjects = nObjects; this.nLinesTotal = nLinesTotal;
			this.width = w; this.height = h; this.nSlices = d; this.wrapped = wrapped;
		}

		/** An empty result (no objects) for a time step that is not segmented. */
		public static Result empty(int w, int h, int d) {
			return new Result(new int[d][w * h], 0, 0, w, h, d, false);
		}
	}

	// ------------------------------------------------------------------ detection

	/**
	 * The image the line detector works on, with NaN, +Infinity and -Infinity set
	 * to 0. Such values occur only in 32-bit channels, e.g. 0/0 and x/0 after
	 * Divide by Background on an empty background. Since the detector's smoothing
	 * spreads each of them over its whole neighbourhood, a few of them can blank
	 * out a channel (on a test channel with 2 % NaN voxels: 0 filaments instead of
	 * 4). Set to 0, they take the value of the empty background they come from. The
	 * copy keeps the voxel size, which the z methods use, and the caller's image is
	 * never changed. An image with only finite values, which includes every 8- and
	 * 16-bit image, is returned as it is, so its results stay the same.
	 */
	static ImagePlus withoutNonFinite(ImagePlus imp) {
		if (ciliaQ_Prep_jnh.CiliaQPrepStatistics.countNonFinite(imp) == 0)
			return imp; // 8- and 16-bit images never hold such values
		ImageStack st = imp.getStack(), copy = new ImageStack(st.getWidth(), st.getHeight());
		for (int s = 1; s <= st.getSize(); s++) {
			float[] p = ((float[]) st.getPixels(s)).clone();
			for (int i = 0; i < p.length; i++) {
				if (!Float.isFinite(p[i]))
					p[i] = 0f; // NaN, +Infinity, -Infinity
			}
			copy.addSlice(st.getSliceLabel(s), new FloatProcessor(st.getWidth(), st.getHeight(), p));
		}
		ImagePlus out = new ImagePlus(imp.getTitle(), copy);
		out.setDimensions(imp.getNChannels(), imp.getNSlices(), imp.getNFrames());
		out.setCalibration(imp.getCalibration().copy());
		return out;
	}

	/** @return The number of NaN voxels of an image (0 unless it is 32-bit);
	 *	for the report's NaN note (CiliaQPrepMain.noteNaN)
	 */
	public static long countNaN(ImagePlus imp) {
		if (imp.getBitDepth() != 32) return 0;
		ImageStack st = imp.getStack();
		long n = 0;
		for (int s = 1; s <= st.getSize(); s++) {
			float[] p = (float[]) st.getPixels(s);
			for (int i = 0; i < p.length; i++) {
				if (p[i] != p[i]) n++;
			}
		}
		return n;
	}

	/**
	 * Detect filaments in every plane of a single-channel, single-timepoint image and link them in z.
	 * Writes nothing: the caller decides the output bit depth once nObjects is known, which is why this
	 * returns a scratch array (the pattern the rest of the Preparator uses).
	 *
	 * @param messageStart	the start of messages, e.g. "Channel 3, time step 2"
	 */
	public static Result detect(ImagePlus channelImp, RidgeSettings rs,  ProgressReporter progress, String messageStart)
			throws IllegalStateException, ciliaQ_Prep_jnh.SettingsRejectedException {
		/*
		 * The detector works on a copy in which NaN and infinite voxels are 0 (see withoutNonFinite). Since every step
		 * below reads channelImp, including the z methods and the clean-up rules, they all see the same values. An image
		 * with only finite values is used as it is.
		 */
		channelImp = withoutNonFinite(channelImp);
		final int W = channelImp.getWidth(), H = channelImp.getHeight(), D = channelImp.getStackSize();

		/*
		 * The line detector needs an image larger than its widest mask, ceil(3.83 sigma) px (LineDetector.check_sigma).
		 * On a smaller image it shows an error for every plane (in a macro the first one ends the run) and then fails on
		 * every plane. So the channel is refused once, here, for ridge detection and the ridge seeds alike.
		 */
		int mask = ciliaQ_Prep_jnh.ij_ridge_detector_steger.LinesUtil.MASK_SIZE(
				ciliaQ_Prep_jnh.ij_ridge_detector_steger.LinesUtil.MAX_SIZE_MASK_2, rs.sigma);
		if (mask >= Math.min(W, H))
			throw new ciliaQ_Prep_jnh.SettingsRejectedException("ridge detection: the image (" + W + " x " + H
					+ " px) is too small for sigma " + ij.IJ.d2s(rs.sigma, 3) + ", the line detector needs more than " + mask
					+ " px in x and y. Lower the expected filament width, or use a larger image");

		// One warning per call (one timepoint) is enough; avoids spam if several planes are slow.
		final boolean[] warned = { false };
		// 45 s for a single plane is far beyond normal; a correctly-thresholded 2048x2048 plane is seconds.
		final SlowWatchdog watchdog = new SlowWatchdog(45_000, () -> {
			if(warned[0]) return;
			warned[0] = true;
			progress.notifyMessage(messageStart + ": ridge detection is taking unusually long on this image. This usually"
					+ " means the thresholds are too permissive and the detector is tracing noise rather"
					+ " than filaments. You can let it finish, but if it does not complete soon, cancel and"
					+ " raise 'contrast sensitivity'. (This message appears once and does not stop"
					+ " processing.)", ProgressReporter.NOTIFICATION);
		});

		/*
		 * The z method. On a single plane all three methods are the same,
		 * so a single plane always takes the classic path (with the clean-up rules).
		 */
		int[][] perVoxel;
		int nLines, failedPlanes;
		if (D > 1 && !RidgeSettings.Z_CLASSIC.equals(rs.zMethod)) {
			RidgeZ.Output o = RidgeZ.detect(channelImp, rs, RidgeSettings.Z_3D.equals(rs.zMethod), progress, watchdog, messageStart);
			perVoxel = o.labels;
			nLines = o.nLines;
			failedPlanes = o.failedPlanes;
		} else {
			int[] nl = new int[2]; // [0] lines detected, [1] planes on which the detector failed
			perVoxel = classic(channelImp, rs, progress, watchdog, nl, messageStart);
			nLines = nl[0];
			failedPlanes = nl[1];
		}
		Result res = numbered(perVoxel, nLines, W, H, D);
		res.failedPlanes = failedPlanes;
		return res;
	}

	/**
	 * Classic 2D (all planes): Steger per plane, every line painted in its plane, lines of neighbouring planes joined where
	 * they share pixels.
	 * Details:
	 *  - the clean-up rules run per plane (RidgeCleanup); the pairs they keep apart are never joined, and the joins through z
	 *    are made best first (largest overlap first), since the order matters once some joins are refused;
	 *  - last, short pieces next to a filament are joined to it or dropped;
	 *  - the minimum and the maximum length apply to the finished object, measured on its projection (length: the longest
	 *    path through its line positions in xy, so a filament seen in several planes counts once); per plane Steger keeps
	 *    pieces of 2 px and more, of any length, so the short in-focus pieces of a tilted filament are not lost and a
	 *    filament longer than the maximum is removed as a whole.
	 * @return labels per plane [z][y*W + x] numbered by object (not yet consecutive); nLinesOut[0] = lines detected,
	 * nLinesOut[1] = planes on which the detector failed
	 */
	static int[][] classic(ImagePlus channelImp, RidgeSettings rs, ProgressReporter progress, SlowWatchdog watchdog, int[] nLinesOut,
			String messageStart) {
		final int W = channelImp.getWidth(), H = channelImp.getHeight(), D = channelImp.getStackSize();
		final OverlapOption overlap = rs.resolveCrossings ? OverlapOption.SLOPE : OverlapOption.NONE;
		final RidgeCleanup rules = rs.cleanup();
		final boolean anyRule = rules.any();
		int[][] perPlane = new int[D][]; // per slice: the label array [y*W + x], local line ids from 1
		int[] perPlaneCount = new int[D]; // per slice: how many lines were rasterised in that plane
		int[] offset = new int[D + 1]; // running start index per slice into the global line numbering
		List<List<float[][]>> linesZ = new ArrayList<List<float[][]>>();
		List<List<int[]>> apartZ = new ArrayList<List<int[]>>();

		for (int z = 0; z < D; z++) {
			progress.updateBarText("Ridge detection slice " + (z + 1) + "/" + D);
			ImageProcessor ip = channelImp.getStack().getProcessor(z + 1);
			int[] lab = new int[W * H];
			List<float[][]> LS = new ArrayList<float[][]>();
			List<int[]> apart = new ArrayList<int[]>();
			try {
				Lines lines = detectPlane(ip, rs, MIN_PIECE, overlap, watchdog);
				checkCap(lines.size(), W, H, z, messageStart);
				for (Line l : lines)
					LS.add(rs.estimateWidth
							? new float[][] { l.getXCoordinates(), l.getYCoordinates(), l.getResponse(),
									l.getLineWidthL(), l.getLineWidthR() }
							: new float[][] { l.getXCoordinates(), l.getYCoordinates(), l.getResponse() });
				nLinesOut[0] += lines.size();
				if (anyRule) {
					rules.setPlane(ip);
					LS = rules.apply(LS, rs.lineWidth, apart);
				}
			} catch (IllegalStateException overCap) {
				/*
				 * The safety cap is fatal for the whole channel, not a per-plane hiccup:
				 * continuing would hit the same wall on the next plane, or exhaust the heap
				 * before it got there.
				 */
				throw overCap;
			} catch (Throwable e) {
				// A cancelled macro or a stopped thread (Abort Macro, the Script Editor's Kill) ends the run
				ciliaQ_Prep_jnh.CiliaQPrepMain.rethrowIfRunEnds(e);					

				if (e instanceof OutOfMemoryError){
					// the next plane would run out of memory too: the image ends, its memory is freed
					throw (OutOfMemoryError) e;
				}
					
				
				// Any other failure on one plane must not lose the others: the plane counts as empty.
				// An ERROR, so the image is flagged, and counted for the report (Result.failedPlanes)
				progress.notifyMessage(messageStart + ": ridge detection failed on plane " + (z + 1) 
						+ " (" + e + ") - the plane counts as empty.",
						ProgressReporter.ERROR);
				nLinesOut[1]++;
				LS = new ArrayList<float[][]>();
				apart = new ArrayList<int[]>();
			}
			int n = 0;
			for (float[][] L : LS)
				rasterise(L, lab, W, H, ++n);
			perPlane[z] = lab;
			perPlaneCount[z] = n;
			linesZ.add(LS);
			apartZ.add(apart);
		}
		offset[0] = 0;
		for (int z = 0; z < D; z++)
			offset[z + 1] = offset[z] + perPlaneCount[z];
		final int totalLines = offset[D];

		// union-find over GLOBAL line ids offset[z] + localId (1..totalLines; 0 is
		// background)
		int[] parent = new int[totalLines + 1];
		for (int i = 0; i <= totalLines; i++)
			parent[i] = i;
		/*
		 * the rules' pairs, by global line id: hard (kink, branch, crossing) bind every
		 * join, soft (parallel) too here - classic has no crossing pairing for them to
		 * give way to. dropHairpins first releases parallel pairs that a nearby plane
		 * traces as one fold.
		 */
		Map<Integer, Set<Integer>> hard = null, soft = null;
		if (anyRule) {
			rules.dropHairpins(linesZ, apartZ, rs.lineWidth);
			hard = new HashMap<Integer, Set<Integer>>();
			soft = new HashMap<Integer, Set<Integer>>();
			for (int z = 0; z < D; z++)
				for (int[] q : apartZ.get(z)) {
					int x = offset[z] + q[0] + 1, y = offset[z] + q[1] + 1;
					Map<Integer, Set<Integer>> m = q[2] == RidgeCleanup.PARALLEL ? soft : hard;
					add(m, x, y);
					add(m, y, x);
				}
		}
		/*
		 * z-link by pixel overlap, largest overlap first (pairs of lines in
		 * neighbouring planes, counted over shared pixels; ties by id)
		 */
		HashMap<Long, Integer> overlapCount = new HashMap<Long, Integer>();
		for (int z = 0; z + 1 < D; z++)
			for (int i = 0; i < W * H; i++) {
				int a = perPlane[z][i], b = perPlane[z + 1][i];
				if (a == 0 || b == 0)
					continue;
				overlapCount.merge(((long) (offset[z] + a) << 32) | ((offset[z + 1] + b) & 0xffffffffL), 1,
						Integer::sum);
			}
		List<Map.Entry<Long, Integer>> order = new ArrayList<Map.Entry<Long, Integer>>(overlapCount.entrySet());
		order.sort((u, v) -> v.getValue().intValue() != u.getValue().intValue() ? v.getValue() - u.getValue()
				: Long.compare(u.getKey(), v.getKey()));
		for (Map.Entry<Long, Integer> e : order)
			join(parent, hard, soft, (int) (e.getKey() >>> 32), (int) (e.getKey() & 0xffffffffL));

		// step 6, last: short pieces next to a filament, joined or dropped
		Set<Integer> dropped = shortPieces(parent, hard, soft, linesZ, offset, D, rs);

		// minimum and maximum length on the object, measured on its line positions in xy
		Map<Integer, Set<Long>> xy = xyByObject(parent, linesZ, offset, D);
		Map<Integer, Double> len = new HashMap<Integer, Double>();
		for (Map.Entry<Integer, Set<Long>> e : xy.entrySet()){
			len.put(e.getKey(), length(e.getValue()));
		}
		int[][] out = new int[D][W * H];
		for (int z = 0; z < D; z++)
			for (int i = 0; i < W * H; i++) {
				int l = perPlane[z][i];
				if (l == 0)
					continue;
				int r = find(parent, offset[z] + l);
				if (!rs.lengthFits(len.get(r)) || dropped.contains(r)){
					continue;
				}
				out[z][i] = r;
			}
		return out;
	}

	/** per object (root): its distinct line positions in xy (rounded to pixels; its length is measured on them) */
	static Map<Integer, Set<Long>> xyByObject(int[] parent, List<List<float[][]>> linesZ, int[] offset, int D) {
		Map<Integer, Set<Long>> xy = new HashMap<Integer, Set<Long>>();
		for (int z = 0; z < D; z++) {
			List<float[][]> LS = linesZ.get(z);
			for (int l = 0; l < LS.size(); l++) {
				Set<Long> s = xy.computeIfAbsent(find(parent, offset[z] + l + 1), k -> new HashSet<Long>());
				float[][] L = LS.get(l);
				for (int i = 0; i < L[0].length; i++)
					s.add(((long) Math.round(L[0][i]) << 32) | (Math.round(L[1][i]) & 0xffffffffL));
			}
		}
		return xy;
	}

	/**
	 * Step 6 on the objects of classic (RidgeShortPieces), in xy only: classic paints every plane a line is seen in, so
	 * the planes say nothing about how far an object extends in z. Joins override the pairs kept apart. Returns the dropped
	 * objects.
	 */
	static Set<Integer> shortPieces(int[] p, Map<Integer, Set<Integer>> hard, Map<Integer, Set<Integer>> soft, List<List<float[][]>> linesZ,
			int[] offset, int D, RidgeSettings rs) {
		Set<Integer> dropped = new HashSet<Integer>();
		final int mode = rs.shortPiecesMode();
		if (mode == RidgeShortPieces.APART)
			return dropped;
		java.util.TreeMap<Integer, List<float[]>> obj = new java.util.TreeMap<Integer, List<float[]>>();
		for (int z = 0; z < D; z++) {
			List<float[][]> LS = linesZ.get(z);
			for (int l = 0; l < LS.size(); l++) {
				float[][] L = LS.get(l);
				List<float[]> ps = obj.computeIfAbsent(find(p, offset[z] + l + 1), k -> new ArrayList<float[]>());
				for (int i = 0; i < L[0].length; i++)
					ps.add(new float[] { L[0][i], L[1][i], 0f });
			}
		}
		Set<Integer> kept = new HashSet<Integer>(); // the objects the minimum length keeps: only these take pieces
		for (Map.Entry<Integer, Set<Long>> e : xyByObject(p, linesZ, offset, D).entrySet())
			if (length(e.getValue()) >= rs.minLength)
				kept.add(e.getKey());
		for (Map.Entry<Integer, Integer> e : RidgeShortPieces.find(obj, kept, rs.lineWidth, 0).entrySet()) {
			if (mode == RidgeShortPieces.DROP) {
				dropped.add(e.getKey());
				continue;
			}
			int r = find(p, e.getKey()), t = find(p, e.getValue());
			if (r == t)
				continue;
			int n = Math.min(r, t), o = Math.max(r, t);
			p[o] = n;
			RidgeZ.mergeForb(hard, n, o);
			RidgeZ.mergeForb(soft, n, o);
		}
		return dropped;
	}

	/**
	 * The z notes for one channel, or null: in-focus / 3D on a stack without voxel size, or Classic with short pieces
	 * joined or dropped (Classic paints every plane a line is seen in, so it cannot tell a standing cilium from a short
	 * piece). Called ONCE per channel by the caller.
	 */
	public static String stackNote(ImagePlus imp, RidgeSettings rs) {
		if (imp.getNSlices() <= 1) return null;
		if (!RidgeSettings.Z_CLASSIC.equals(rs.zMethod)) {
			if (imp.getCalibration().scaled()) return null;
			return "ridge detection (" + rs.zMethodToken() + "): this stack has no voxel size, so voxels are treated as"
					+ " cubes and filaments stacked in z join too easily. Set the voxel size (Image > Properties) and run again.";
		}
		if (RidgeSettings.SHORT_APART.equals(rs.shortPieces)) return null;
		return "ridge detection (classic): short pieces are set to '" + rs.shortPieces + "'. Classic has no z"
				+ " information, so an upright (standing) cilium - short in x,y but tall in z - can be mistaken for a short piece and "
				+ (RidgeSettings.SHORT_DROP.equals(rs.shortPieces) ? "dropped" : "merged into a neighbour") + ". With standing cilia,"
				+ " use the 'in-focus' or '3D' z method, or set short pieces to 'keep apart' (CiliaQ's minimum size filter can then"
				+ " remove the short pieces).";
	}
	
	/** Steger on one plane, timed by the watchdog */
	static Lines detectPlane(ImageProcessor ip, RidgeSettings rs, double minLength, OverlapOption overlap, SlowWatchdog watchdog) {
		LineDetector det = new LineDetector().setLineWidth(rs.lineWidth);	// The resolver gets the user's width
		watchdog.arm();						// start the clock for THIS plane
		try {
			return det.detectLines(ip, rs.sigma, rs.upperThreshold, rs.lowerThreshold, minLength,
					0,	// 0: no maximum per plane
					rs.darkLine,
					rs.correctPosition, rs.estimateWidth, rs.extendLine, overlap);
		} finally {
			watchdog.disarm();				// plane finished (or threw) - stop the clock
		}
	}

	/** Steger's minimum length per plane, in px: the user's minimum and maximum apply to the finished object. */
	static final double MIN_PIECE = 2;

	/** The longest step of the length between two line positions, in px in x and in y: bridges a missing pixel. */
	static final int LENGTH_STEP = 2;

	/**
	 * The length of an object in px: the longest of the shortest paths through its line positions in xy (Math.round of
	 * the line points, as xyByObject keys them), in steps of up to LENGTH_STEP px in x and y, each as long as it is, plus
	 * one pixel for the two half pixels at the ends (a straight line over n pixels: n). A filament seen in several planes
	 * counts once, also where its positions differ by a pixel from plane to plane, and a diagonal counts its real length.
	 * Two sweeps (from any position to the farthest, from there to the farthest again) give the longest path: exactly on
	 * a tree, closely on the band of positions of a filament; a branched object is measured along its longest path. Pieces
	 * farther apart than LENGTH_STEP (an object joined across a gap) are joined at their nearest positions, the nearest piece
	 * first, as RidgeZ.bridge joins the pieces of a painted object (and at most BRIDGES times): the length runs through these
	 * joins, as along the painted object.
	 */
	static double length(Set<Long> xy) {
		final int n = xy.size();
		if (n < 2)
			return n;
		long[] key = new long[n];
		HashMap<Long, Integer> at = new HashMap<Long, Integer>(2 * n);
		int k = 0;
		for (long p : xy) {
			key[k] = p;
			at.put(p, k++);
		}
		final int s = LENGTH_STEP, most = (2 * s + 1) * (2 * s + 1) - 1;
		int[][] nb = new int[n][];
		double[][] nd = new double[n][];
		int[] tn = new int[most];
		double[] td = new double[most];
		for (int i = 0; i < n; i++) {
			int x = (int) (key[i] >> 32), y = (int) key[i], c = 0;
			for (int dy = -s; dy <= s; dy++)
				for (int dx = -s; dx <= s; dx++) {
					if (dx == 0 && dy == 0)
						continue;
					Integer j = at.get(((long) (x + dx) << 32) | ((y + dy) & 0xffffffffL));
					if (j == null)
						continue;
					tn[c] = j;
					td[c++] = Math.sqrt(dx * dx + dy * dy);
				}
			nb[i] = java.util.Arrays.copyOf(tn, c);
			nd[i] = java.util.Arrays.copyOf(td, c);
		}
		bridgePieces(key, nb, nd);
		double[] d = new double[n];
		java.util.Arrays.fill(d, Double.POSITIVE_INFINITY);
		boolean[] measured = new boolean[n];
		List<Integer> part = new ArrayList<Integer>();
		double longest = 0;
		for (int start = 0; start < n; start++) {
			if (measured[start])
				continue;
			part.clear();
			int far = (int) sweep(start, nb, nd, d, part)[0];
			for (int i : part) {
				measured[i] = true;
				d[i] = Double.POSITIVE_INFINITY;
			}
			part.clear();
			longest = Math.max(longest, sweep(far, nb, nd, d, part)[1]);
			for (int i : part)
				d[i] = Double.POSITIVE_INFINITY;
		}
		return longest + 1;
	}

	/** The most joins of pieces for one length, as RidgeZ.bridge makes at most for one painted object. */
	static final int BRIDGES = 50;

	/**
	 * Joins the pieces of the positions (key; neighbour lists nb, steps nd), the nearest piece first: from the piece of
	 * the first position, each time the piece nearest to the pieces joined so far, with one step between their nearest
	 * positions (as long as it is), at most BRIDGES times. The same order as RidgeZ.bridge, with its k-d tree.
	 */
	static void bridgePieces(long[] key, int[][] nb, double[][] nd) {
		final int n = key.length;
		int[] piece = new int[n];
		java.util.Arrays.fill(piece, -1);
		int pieces = 0;
		java.util.ArrayDeque<Integer> stack = new java.util.ArrayDeque<Integer>();
		for (int i = 0; i < n; i++) {
			if (piece[i] >= 0)
				continue;
			piece[i] = pieces;
			stack.push(i);
			while (!stack.isEmpty()) {
				int u = stack.pop();
				for (int v : nb[u])
					if (piece[v] < 0) {
						piece[v] = pieces;
						stack.push(v);
					}
			}
			pieces++;
		}
		if (pieces < 2)
			return;
		List<float[]> ps = new ArrayList<float[]>(n);
		for (int i = 0; i < n; i++)
			ps.add(new float[] { (int) (key[i] >> 32), (int) key[i], 0f });
		boolean[] joined = new boolean[n];
		for (int i = 0; i < n; i++)
			joined[i] = piece[i] == piece[0];
		for (int b = 0; b < BRIDGES; b++) {
			int m = 0;
			for (int j = 0; j < n; j++)
				if (!joined[j])
					m++;
			if (m == 0)
				return;
			int[] js = new int[m];
			m = 0;
			for (int j = 0; j < n; j++)
				if (!joined[j])
					js[m++] = j;
			RidgeZ.NearestTree t = new RidgeZ.NearestTree(ps, js, 0);	// a = 0: in xy
			double best = Double.MAX_VALUE;
			int bi = -1, bj = -1;
			for (int i = 0; i < n; i++) {
				if (!joined[i])
					continue;
				double[] r = t.nearest(ps.get(i), best);
				if (r[0] >= 0) {
					best = r[1];
					bi = i;
					bj = (int) r[0];
				}
			}
			if (bi < 0)
				return;
			double step = Math.sqrt(best);
			nb[bi] = java.util.Arrays.copyOf(nb[bi], nb[bi].length + 1);
			nb[bi][nb[bi].length - 1] = bj;
			nd[bi] = java.util.Arrays.copyOf(nd[bi], nd[bi].length + 1);
			nd[bi][nd[bi].length - 1] = step;
			nb[bj] = java.util.Arrays.copyOf(nb[bj], nb[bj].length + 1);
			nb[bj][nb[bj].length - 1] = bi;
			nd[bj] = java.util.Arrays.copyOf(nd[bj], nd[bj].length + 1);
			nd[bj][nd[bj].length - 1] = step;
			int pj = piece[bj];
			for (int j = 0; j < n; j++)
				if (piece[j] == pj)
					joined[j] = true;
		}
	}

	/** Shortest paths from one position over its part (collected in part); returns {the farthest position, its distance}. */
	static double[] sweep(int from, int[][] nb, double[][] nd, double[] d, List<Integer> part) {
		java.util.PriorityQueue<double[]> q = new java.util.PriorityQueue<double[]>((u, v) -> Double.compare(u[0], v[0]));
		d[from] = 0;
		part.add(from);
		q.add(new double[] { 0, from });
		int far = from;
		while (!q.isEmpty()) {
			double[] t = q.poll();
			int i = (int) t[1];
			if (t[0] > d[i])
				continue;
			if (d[i] > d[far])
				far = i;
			for (int m = 0; m < nb[i].length; m++) {
				int j = nb[i][m];
				double v = d[i] + nd[i][m];
				if (v < d[j]) {
					if (d[j] == Double.POSITIVE_INFINITY)
						part.add(j);
					d[j] = v;
					q.add(new double[] { v, j });
				}
			}
		}
		return new double[] { far, d[far] };
	}

	/** the safety cap on lines per plane (see LINE_CAP_DIVISOR) */
	static void checkCap(int nLines, int W, int H, int z, String messageStart) {
		int cap = Math.max(2000, (W * H) / LINE_CAP_DIVISOR);
		if (nLines > cap) {
			throw new IllegalStateException(messageStart + ": ridge detection produced " + nLines
					+ " lines on plane " + (z + 1) + ", above the safety cap of " + cap
					+ ". The thresholds are too permissive for this image - raise 'contrast sensitivity'.");
		}
	}

	/**
	 * Final labels: consecutive positive integers from 1, in order of the first painted voxel (scan order: plane, then
	 * y*W + x), so labels never skip a value and nObjects is the number of objects present. Labels wrap at 2^24, above which
	 * float32 can no longer hold consecutive integers exactly; a wrap is reported rather than silently producing duplicates.
	 */
	static Result numbered(int[][] perVoxel, int nLines, int W, int H, int D) {
		HashMap<Integer, Integer> idOf = new HashMap<Integer, Integer>();
		boolean wrapped = false;
		int[][] out = new int[D][W * H];
		for (int z = 0; z < D; z++) for (int i = 0; i < W * H; i++) {
			int v = perVoxel[z][i]; if (v == 0) continue;
			Integer id = idOf.get(v);
			if (id == null) {
				int next = idOf.size() + 1;
				if (next > MAX_LABEL) { wrapped = true; next = ((idOf.size()) % MAX_LABEL) + 1; }
				id = next; idOf.put(v, id);
			}
			out[z][i] = id;
		}
		return new Result(out, idOf.size(), nLines, W, H, D, wrapped);
	}

	/**
	 * a join that honours the kept-apart pairs; the forbidden sets follow the
	 * merged root
	 */
	private static void join(int[] p, Map<Integer, Set<Integer>> hard, Map<Integer, Set<Integer>> soft, int a, int b) {
		int x = find(p, a), y = find(p, b);
		if (x == y)
			return;
		if (hard != null) {
			Set<Integer> f = hard.get(x);
			if (f != null && f.contains(y))
				return;
		}
		if (soft != null) {
			Set<Integer> f = soft.get(x);
			if (f != null && f.contains(y))
				return;
		}
		int r = Math.min(x, y), o = Math.max(x, y);
		p[o] = r;
		RidgeZ.mergeForb(hard, r, o);
		RidgeZ.mergeForb(soft, r, o);
	}
	
	private static void add(Map<Integer, Set<Integer>> m, int x, int y) {
		m.computeIfAbsent(x, k -> new HashSet<Integer>()).add(y);
	}

	/**
	 * Paint one detected line into the per-plane label array.
	 *
	 * The Steger detector returns a line as a sequence of sub-pixel points along its centre. This stamps a
	 * filled DISC at each point, so the whole line is drawn with thickness: the disc radius is half the
	 * line's locally estimated width (when estimateWidth is on), giving a thin line where the structure is
	 * thin and a wider one where it is wide. If width estimation is off, or unavailable at a point, a
	 * minimal radius is used so the line is still at least one pixel thick.
	 *
	 * FIRST WRITER WINS: a voxel is claimed only if it is still background (0). Earlier lines therefore keep
	 * their pixels where lines overlap, rather than being overwritten. One consequence is that a line whose
	 * footprint is entirely covered by earlier lines paints nothing - which is why object numbering later
	 * counts PAINTED voxels, not line indices (see numbered()).
	 *
	 * @param L             the line as rows {x, y, response} or, with estimated widths, {x, y, response, width left, width right}
	 * @param lab           the plane's label array [y*W + x] to paint into; 0 = background
	 * @param W, H          plane dimensions, for bounds checking and indexing
	 * @param id            the local (per-plane) label to write for this line
	 */
	private static void rasterise(float[][] L, int[] lab, int W, int H, int id) {
		float[] xs = L[0], ys = L[1];
		float[] wl = L.length > 4 ? L[3] : null;
		float[] wr = L.length > 4 ? L[4] : null;
		for (int i = 0; i < xs.length; i++) {
			double halfWidth = (wl != null && wr != null && i < wl.length && i < wr.length)
					? Math.max(0.5, (wl[i] + wr[i]) / 2.0) : 1.0;
			int r = (int) Math.ceil(halfWidth);
			for (int dy = -r; dy <= r; dy++) {
				for (int dx = -r; dx <= r; dx++) {
					if (dx * dx + dy * dy > halfWidth * halfWidth) continue;
					int x = (int) Math.round(xs[i]) + dx, y = (int) Math.round(ys[i]) + dy;
					if (x < 0 || x >= W || y < 0 || y >= H) continue;
					if (lab[y * W + x] == 0) lab[y * W + x] = id;
				}
			}
		}
	}

	/**
	 * Union-find "find": return the ROOT of the group that element a belongs to, by following parent
	 * pointers up until one points to itself. Flattens the path on the way (p[a] = p[p[a]]) so later
	 * lookups on the same branch are faster.
	 */
	private static int find(int[] p, int a) {
		while (p[a] != a) {
			p[a] = p[p[a]];
			a = p[a];
		}
		return a;
	}

	// ------------------------------------------------------------------ bit depth

	/** Smallest bit depth that can hold labels 0..nObjects as exact integers. */
	public static int requiredBitDepth(int nObjects) {
		if (nObjects <= 255) return 8;
		if (nObjects <= 65535) return 16;
		return 32;
	}

	/**
	 * Promote an image to a deeper bit depth KEEPING EVERY VALUE IDENTICAL.
	 *
	 * Deliberately does NOT use ij.process.ImageConverter: its behaviour depends on the static global
	 * ImageConverter.setDoScaling(boolean), which any other plugin in the session may have flipped, and
	 * scaling would destroy label values and alter intensity channels. Copying voxel by voxel is exact
	 * for 8 -> 16 and for 8/16 -> 32 (integers up to 2^24 are exact in float32).
	 *
	 * @return a new ImagePlus with the same dimensions, calibration, "Info" metadata and values;
	 * 			or the input unchanged if it is already deep enough.
	 */
	public static ImagePlus promoteKeepingValues(ImagePlus imp, int targetBitDepth) {
		if (imp.getBitDepth() >= targetBitDepth) {
			// already deep enough - nothing to do
			return imp;
		}
		
		final int W = imp.getWidth(), H = imp.getHeight();
		final int nC = imp.getNChannels(), nZ = imp.getNSlices(), nT = imp.getNFrames();
		ImageStack src = imp.getStack();
		ImageStack dst = new ImageStack(W, H);	// the promoted stack we build up
		for (int i = 1; i <= src.getSize(); i++) {
			// copy every slice of the (flat) stack
			ImageProcessor sp = src.getProcessor(i);
			
			// a deeper processor of the target type; 16-bit -> ShortProcessor, 32-bit -> FloatProcessor
			ImageProcessor dp = (targetBitDepth == 16) ? new ShortProcessor(W, H)
					: new FloatProcessor(W, H);
			for (int k = 0; k < W * H; k++) dp.setf(k, sp.getf(k));
			dst.addSlice(src.getSliceLabel(i), dp);	// keep the original slice label
		}
		ImagePlus out = new ImagePlus(imp.getTitle(), dst);
		out.setCalibration(imp.getCalibration());
		out.setProperty("Info", imp.getProperty("Info"));	// the input's metadata (Image > Show Info), as without a promotion
		out.setDimensions(nC, nZ, nT);
		if (nC > 1) out.setOpenAsHyperStack(true);	// a multi-channel stack must be a hyperstack

		/*
		 * Carry over composite mode and the per-channel LUTs. Without this the promoted image comes back
		 * with composite = false and every channel LUT lost, so a Glasbey LUT applied to an earlier
		 * channel is wiped as soon as a later channel triggers promotion. (Pixel values are preserved
		 * regardless; it is only the display state that would otherwise be thrown away.)
		 */
		if (imp.isComposite() && nC > 1) {
			CompositeImage src2 = (CompositeImage) imp;
			CompositeImage co = new CompositeImage(out, src2.getMode());	// same composite display mode
			for (int c = 1; c <= nC; c++) {										// copy each channel's lookup table across
				LUT l = src2.getChannelLut(c);
				if (l != null) co.setChannelLut(l, c);
			}
			co.setCalibration(imp.getCalibration());
			co.setProperty("Info", imp.getProperty("Info"));
			return co;
		}
		return out;
	}

	// ------------------------------------------------------------------ LUT

	/**
	 * Apply a Glasbey LUT to one channel so a label image is readable at a glance. A Glasbey LUT gives
	 * neighbouring label values very different colours, so adjacent objects are easy to tell apart.
	 * glasbey_on_dark keeps index 0 black, which is what background should look like.
	 * Silently does nothing if the LUT file is not present, since this is cosmetic.
	 */
	public static void applyGlasbeyLut(ImagePlus imp, int channel) {
		try {
			// preferred first; fall back to other Glasbey variants if the dark one is not installed.
			// LutLoader.getLut finds a LUT by name in Fiji's luts folder, reads the binary and the text
			// formats (Fiji's Glasbey LUTs are text; glasbey.lut has a header row), and returns null without
			// a message if the LUT is not installed.
			String[] candidates = { "glasbey_on_dark", "glasbey_inverted", "glasbey" };
			java.awt.image.IndexColorModel cm = null;
			for (int i = 0; i < candidates.length && cm == null; i++) {
				cm = ij.plugin.LutLoader.getLut(candidates[i]);	// stop at the first that exists
			}
			if (cm == null) return;	// no Glasbey LUT installed - leave the display as is

			byte[] r = new byte[256], g = new byte[256], b = new byte[256];
			cm.getReds(r); cm.getGreens(g); cm.getBlues(b);
			r[0] = 0; g[0] = 0; b[0] = 0;	// index 0 is background (labels start at 1): keep it black, as before
			LUT lut = new LUT(r, g, b);
			
			if (imp.isComposite()) {
				// multi-channel: set the LUT on this channel alone, leaving the others untouched
				((CompositeImage) imp).setChannelLut(lut, channel);
			} else {
				// single-channel: the LUT applies to the whole image
				imp.getProcessor().setColorModel(lut);
			}
		} catch (Throwable e) {
			// Never let a missing or malformed LUT stop a segmentation run; a cancelled run still ends
			ciliaQ_Prep_jnh.CiliaQPrepMain.rethrowIfRunEnds(e);
		}
	}

	// ------------------------------------------------------------------ writing

	/**
	 * Write one timepoint's labels into the output image.
	 *
	 * Copies the per-slice label arrays from a detection Result into the given channel/frame of the
	 * output hyperstack. The output image must already be deep enough to hold the label values exactly -
	 * promote it with promoteKeepingValues before calling this, or large labels will be truncated.
	 *
	 * @param res             the detection result, holding labels[slice][y*width + x]
	 * @param writeImp        the output image to write into (already at a sufficient bit depth)
	 * @param channelWriteImp the 1-based channel in writeImp to write the labels to
	 * @param frame           the 0-based timepoint; converted to 1-based for ImageJ's stack index
	 */
	public static void writeLabels(Result res, ImagePlus writeImp, int channelWriteImp, int frame) {
		for (int s = 0; s < res.nSlices; s++) {
			/* ImageJ stack indices are 1-based for channel/slice/frame; getStackIndex returns 1-based,
			 * so subtract 1 to get the 0-based index that setVoxel expects for the z/stack position */
			int idx = writeImp.getStackIndex(channelWriteImp, s + 1, frame + 1) - 1;
			for (int x = 0; x < res.width; x++) {
				for (int y = 0; y < res.height; y++) {
					// res.labels is laid out as y*width + x; write it to voxel (x, y, idx)
					writeImp.getStack().setVoxel(x, y, idx, res.labels[s][y * res.width + x]);
				}
			}
		}
	}

	/**
	 * Runs {@code onSlow} once if {@code armMillis} elapse before disarm() is called. Used to warn, without
	 * blocking or interrupting, when a single detectLines() call is taking unusually long - the symptom of
	 * thresholds so permissive that the detector is tracing noise. Never stops the work it watches.
	 */
	static final class SlowWatchdog {
		private final javax.swing.Timer timer;		// Swing timer fires on the EDT, fine for a message
		SlowWatchdog(int armMillis, Runnable onSlow){
			timer = new javax.swing.Timer(armMillis, e -> onSlow.run());
			timer.setRepeats(false);
		}
		void arm(){ timer.restart(); }
		void disarm(){ timer.stop(); }
	}
	
	/** Utility class - static methods only; never instantiated. */
	private RidgeSegmenter() { }
}
