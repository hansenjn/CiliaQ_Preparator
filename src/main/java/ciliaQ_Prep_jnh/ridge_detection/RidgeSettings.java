package ciliaQ_Prep_jnh.ridge_detection;

import ij.gui.GenericDialog;
import ij.IJ;

import ciliaQ_Prep_jnh.CiliaQPrepStatistics.Numbers;

/**
 * CiliaQ Preparator - settings for RIDGE DETECTION (Steger line detector).
 *
 * Holds the per-channel parameters for detecting FILAMENTOUS structures (cilia, flagella) with the
 * Steger ridge/line detector. Follows the same pattern as the other per-channel settings objects
 * (ProcessSettings, SpotSettings, ExpansionSettings): an instance is produced either by its own dialog
 * (initByGD) or by initDefault() when settings are loaded from a metadata file or a macro.
 *
 * SIMPLE vs ADVANCED PARAMETERS.
 * The user is expected to set only three intuitive values - the expected filament width, a contrast
 * sensitivity, and a minimum length. The Steger detector itself, however, needs a Gaussian sigma and
 * an upper/lower threshold pair that act on the image's SECOND-DERIVATIVE response, not on intensity.
 * These are DERIVED from the simple values plus the channel's intensity statistics (see deriveFrom),
 * and are exposed in an "advanced" section only so an expert can override them.
 *
 * Z-STACKS AND CLEAN-UP. The z method decides how the lines of the planes become objects: classic 2D
 * (every plane a line is found in, joined by overlap), 2D in-focus plane (each detection only in its in-focus plane),
 * or 3D (in-focus plane plus pairing of crossing branches across planes). The clean-up rules (RidgeCleanup) then
 * keep lines apart that belong to different filaments: copy (out-of-focus copies, in-focus and 3D only), kink,
 * branch, crossing, parallel with the turn release, in that order.
 * On a single plane all three z methods give the same result. Once the objects are
 * made, short pieces (separate objects within 1 width of a longer object and reaching less than 2 widths from there)
 * join that object by default; they can instead be dropped, or kept as objects of their own (RidgeShortPieces; in
 * in-focus and 3D a standing cilium is never a short piece). In z-stacks with in-focus or 3D, forks at the ends of
 * the objects are then trimmed (trimForks, RidgeZ.trimForkEnds). The minimum and maximum length act last, on the
 * joined objects.
 *
 * WHY THE DERIVATION LIVES HERE, NOT IN THE DIALOG.
 * Fiji's own Ridge Detection plugin computes sigma and the thresholds inside its dialog listener. That
 * listener never fires in macro or headless mode, so a macro caller would silently receive unconverted
 * defaults. To avoid that, deriveFromRange(...) is a plain method that the PROCESSING code calls
 * unconditionally; the advanced dialog only pre-fills its fields with the same formula on a 0-255 range,
 * as a guide.
 *
 * ROUND-TRIP.
 * report() writes these settings into the _CQP.txt metadata file as tab-indented key/value lines, and
 * the reader in CiliaQPrepMain parses them back. The derived values are written only once they exist
 * (after deriveFrom has run for a channel), so the metadata never states a threshold that was not used.
 * 
 * STEGER LINE DETECTOR
 * This technique bases on
 *  
 * > Steger, C., 1998. An unbiased detector of curvilinear structures.
 * IEEE Transactions on Pattern Analysis and Machine Intelligence, 20(2), pp.113–125.
 * 
 * and follows ImageJ's implementation: https://imagej.net/plugins/ridge-detection.
 *
 * Added in v0.2.1.
 *
 * @author Jan N. Hansen
 */
public class RidgeSettings implements Cloneable {

	static final String pluginName = ciliaQ_Prep_jnh.CiliaQPrepMain.PLUGIN_NAME;
	static final String pluginVersion = ciliaQ_Prep_jnh.CiliaQPrepMain.PLUGIN_VERSION;
	
	/** Simple section - what the user is expected to set. */
	public double lineWidth = 2.0;			// pixels, IN THE PREPROCESSED IMAGE
	public double sensitivity = 8.0;		// line contrast = sensitivity x signal range; 8 suits sparse cilia in noisy ICC IF images (judged by eye on 29 stacks)
	public double minLength = 5.0;			// pixels; on z-stacks (in-focus, 3D) it judges the object after the fork trim (step 7)
	public boolean resolveCrossings = true;	// OverlapOption.SLOPE when true; on stacks classic only; in-focus always resolves, 3D pairs crossings itself

	/** z-stacks: how the lines of the planes become objects. Same result on a single plane. */
	public static final String Z_CLASSIC = "Classic 2D (all planes)", Z_INFOCUS = "2D in-focus plane",
			Z_3D = "3D (in-focus plane and crossing pairing)";
	public static final String [] Z_METHODS = { Z_CLASSIC, Z_INFOCUS, Z_3D };
	public String zMethod = Z_INFOCUS;

	/** Clean-up rules, in the order they run (see RidgeCleanup). */
	public boolean copyRule = false;		// drop out-of-focus copies (in-focus and 3D only)
	public double copyRatio = 4.0;			// a copy is dropped when a point this much brighter lies in another plane beside it
	public double copyReach = 1.5;			// ... within this many line widths of it (raise it for copies shifted further sideways)
	
	public boolean kinkRule = false;		// cut lines at sharp bends
	public double kinkAngle = 25.0;			// degrees
	
	public boolean branchRule = false;
	
	/** step 6: what happens to a short piece next to a filament (a separate object; forks that are part of the
	 *  filament are trimmed in step 7) */
	public static final String SHORT_JOIN = "join their filament", SHORT_DROP = "drop", SHORT_APART = "keep apart";
	public static final String [] SHORT_CHOICES = { SHORT_JOIN, SHORT_DROP, SHORT_APART };
	public String shortPieces = SHORT_JOIN;
	
	/** step 7 (z-stacks, in-focus and 3D): forks at filament ends are trimmed within this many line widths of each
	 *  end; 0 = off (RidgeZ.trimForkEnds) */
	public double trimForks = 1.5;
	
	public boolean crossingRule = false;	// for long filaments that cross; off by default, for short cilia (RidgeCleanup: crossing)
	public boolean parallelRule = false;
	public boolean turnRelease = true;		// sub-option of the parallel rule

	/** Advanced section - derived from the above unless the user overrides them. */
	public double sigma = 0.0;
	public double upperThreshold = 0.0;
	public double lowerThreshold = 0.0;
	public double contrastHigh = 0.0;
	public double contrastLow = 0.0;
	public double maxLength = 0.0;			// 0 = unlimited; like the minimum, it applies to the finished object (lengthFits)
	public boolean darkLine = false;
	public boolean correctPosition = true;
	public boolean estimateWidth = true;
	public boolean extendLine = true;
	public double zProfileSmoothing = 0.0;	// px; 0 = automatic: sigmaForWidth(lineWidth)
	public double turnAngle = 25.0;			// turn release: degrees between a runner's end and the line it turns onto
	public double turnTangent = 2.0;		// turn release: directions measured over this many line widths
	public double turnContinuity = 0.9;		// turn release: brightest path at least this x the runners' ridge level

	/** True once the user has typed into an advanced field, so derivation must not overwrite it. */
	public boolean advancedOverride = false;

	/**
	 * Ratio of lower to upper threshold (the contrast->threshold conversion is linear). A nonzero lower
	 * threshold stops lines extending indefinitely into faint background. 0.6 is a starting value close
	 * to the usual hysteresis convention of one half, not a calibrated constant.
	 */
	public static final double LOW_TO_HIGH = 0.6;

	private RidgeSettings() {
		super();
	}

	public static RidgeSettings initDefault() {
		return new RidgeSettings();
	}

	// ------------------------------------------------------------------ the conversion

	/** Gaussian sigma from the expected line width, matching Fiji's Ridge Detection dialog. */
	public static double sigmaForWidth(double lineWidth) {
		return lineWidth / (2.0 * Math.sqrt(3.0)) + 0.5;
	}

	/**
	 * Contrast -> threshold, as Fiji's Ridge Detection computes it, without its rounding. The 0.17 factor is essential;
	 * the thresholds act on the SECOND-DERIVATIVE response, not on intensity, so they cannot be derived as a simple
	 * fraction of the intensity range.
	 * New compared to Fiji's Ridge Detection: no floor(). Fiji's dialog rounds the raw value down to whole
	 * units, as it takes 8-bit grey values; here that set every contrast below about 11.5 (width 6) to 0, so channels
	 * with small ranges, such as Divide by Background (values around 1), were refused at every usual sensitivity.
	 */
	public static double thresholdForContrast(double lineWidth, double contrast) {
		double s = sigmaForWidth(lineWidth);
		double halfWidth = lineWidth / 2.0;
		double raw = Math.abs(-2.0 * contrast * halfWidth
				/ (Math.sqrt(2.0 * Math.PI) * s * s * s)
				* Math.exp(-(halfWidth * halfWidth) / (2.0 * s * s)));
		return 0.17 * raw;
	}

	/** Macro token of the z method (no spaces): classic, in-focus, 3D. */
	public String zMethodToken() {
		return Z_CLASSIC.equals(zMethod) ? "classic" : Z_3D.equals(zMethod) ? "3D" : "in-focus";
	}

	/** The z method for a macro token (case-insensitive: classic, in-focus, 3D), or null if unknown. */
	public static String zMethodFromToken(String token) {
		if (token == null) return null;
		String t = token.trim().toLowerCase(java.util.Locale.ROOT);	// ROOT: in a Turkish locale "I" would not lower to "i"
		if (t.equals("classic")) return Z_CLASSIC;
		if (t.equals("in-focus") || t.equals("infocus")) return Z_INFOCUS;
		if (t.equals("3d")) return Z_3D;
		return null;
	}

	/** Macro token of the short-piece handling (no spaces): join, drop, apart. */
	public String shortPiecesToken() {
		return SHORT_DROP.equals(shortPieces) ? "drop" : SHORT_APART.equals(shortPieces) ? "apart" : "join";
	}

	/** The short-piece handling for a macro token (case-insensitive: join, drop, apart), or null if unknown. */
	public static String shortPiecesFromToken(String token) {
		if (token == null) return null;
		String t = token.trim().toLowerCase(java.util.Locale.ROOT);
		if (t.equals("join")) return SHORT_JOIN;
		if (t.equals("drop")) return SHORT_DROP;
		if (t.equals("apart") || t.equals("keep-apart")) return SHORT_APART;
		return null;
	}

	/**
	 * Whether a finished object of this length (px, RidgeSegmenter.length; in-focus and 3D add the z extent) is kept: at
	 * least the minimum length and, when one is set, at most the maximum.
	 */
	boolean lengthFits(double length) {
		return length >= minLength && (maxLength <= 0 || length <= maxLength);
	}

	/** The step-6 mode for RidgeShortPieces (APART, JOIN or DROP). */
	int shortPiecesMode() {
		return SHORT_DROP.equals(shortPieces) ? RidgeShortPieces.DROP : SHORT_APART.equals(shortPieces) ? RidgeShortPieces.APART : RidgeShortPieces.JOIN;
	}

	/** The z-profile smoothing in use: the user's value, or (0 = automatic) the bar-formula sigma of the line width. */
	public double effectiveZProfileSmoothing() {
		return zProfileSmoothing > 0 ? zProfileSmoothing : sigmaForWidth(lineWidth);
	}

	/** The clean-up rules as set here, for one detection run (RidgeCleanup keeps per-run state). */
	public RidgeCleanup cleanup() {
		RidgeCleanup rc = new RidgeCleanup();
		rc.kinkAngle = kinkRule ? kinkAngle : 0;
		rc.branch = branchRule;
		rc.crossing = crossingRule;
		rc.parallel = parallelRule;
		rc.turnRelease = turnRelease;
		rc.turnAngle = turnAngle;
		rc.turnTangent = turnTangent;
		rc.turnContinuity = turnContinuity;
		return rc;
	}

	/**
	 * @return true once sigma and the thresholds hold values that were actually used, i.e. after
	 * deriveFrom has run or because the user supplied them. sigma is the marker: it is 0 in a fresh
	 * settings object and strictly positive afterwards, since sigmaForWidth adds 0.5.
	 */
	public boolean isDerived() {
		return sigma > 0.0;
	}

	/**
	 * Fill in sigma / thresholds from the simple settings and the channel statistics.
	 * MUST be called from the processing code, not only from the dialog, or macro runs get defaults.
	 *
	 * The signal range is how far lines stand out from the median: up to p99.9 for bright lines, down to p0.1 for
	 * dark lines. Then the derivation is the same for both, so a dark line on an inverted image gives exactly the
	 * thresholds of the bright line on the original.
	 *
	 * @param median			median of the channel
	 * @param lowPercentile		p0.1 of the same channel (used for dark lines)
	 * @param highPercentile	p99.9 of the same channel (used for bright lines; what was calibrated)
	 */
	public void deriveFrom(double median, double lowPercentile, double highPercentile) {
		deriveFromRange(darkLine ? median - lowPercentile : highPercentile - median);
	}

	/** 
	 * The derivation for a given signal range (the line contrast at sensitivity 1).
	 * */
	public void deriveFromRange(double signalRange) {
		if (advancedOverride) return;
		this.contrastHigh = sensitivity * Math.max(0.0, signalRange);
		this.contrastLow = LOW_TO_HIGH * this.contrastHigh;
		this.sigma = sigmaForWidth(lineWidth);
		/*	No "255 - contrast" flip for dark lines (Fiji's dialog has one because users type absolute 8-bit grey values
		 *	there). Here the contrast is a difference, and the detector compares the magnitude of the second derivative,
		 *	which is the same for a dark and a bright line of equal contrast. */
		this.upperThreshold = thresholdForContrast(lineWidth, contrastHigh);
		this.lowerThreshold = thresholdForContrast(lineWidth, contrastLow);
	}

	/**
	 * The checks that need no image. CiliaQPrepMain.validateSettings runs them before processing starts, so an
	 * impossible value stops the run before any image is opened; rejectionReason runs them again during processing.
	 *
	 * @return null when acceptable, otherwise the reason to report and abort with.
	 */
	public String settingsRejectionReason() {
		if (!(lineWidth > 0.0))	// !(x > 0) and the like, so that NaN (no number) is refused too
			return "ridge detection: the expected filament width must be above 0 px (got " + IJ.d2s(lineWidth, 2) + ")";
		if (!advancedOverride && !(sensitivity > 0.0))
			return "ridge detection: the contrast sensitivity must be above 0 (got " + IJ.d2s(sensitivity, 2)
					+ ") - at 0 the derived threshold is 0 and the detector traces noise";
		if (!(minLength >= 0.0))
			return "ridge detection: the minimum filament length must be 0 or above (got " + IJ.d2s(minLength, 1) + ")";
		if (copyRule && !(copyRatio > 1.0))
			return "ridge detection: the copy brightness ratio must be above 1 (got " + IJ.d2s(copyRatio, 2) + ")";
		if (copyRule && !(copyReach > 0.0))
			return "ridge detection: the copy reach must be above 0 line widths (got " + IJ.d2s(copyReach, 2) + ")";
		if (!(trimForks >= 0.0))
			return "ridge detection: the fork trim must be 0 (off) or above (got " + IJ.d2s(trimForks, 2) + " line widths)";
		if (kinkRule && !(kinkAngle > 0.0 && kinkAngle < 180.0))
			return "ridge detection: the kink angle must lie between 0 and 180 degrees (got " + IJ.d2s(kinkAngle, 1) + ")";
		if (parallelRule && turnRelease && !(turnAngle > 0.0 && turnAngle < 90.0 && turnTangent > 0.0 && turnContinuity >= 0.0 && turnContinuity <= 1.0))
			return "ridge detection: turn release needs an angle between 0 and 90 degrees, a tangent above 0 line widths"
					+ " and a continuity between 0 and 1 (got " + IJ.d2s(turnAngle, 1) + ", " + IJ.d2s(turnTangent, 2) + ", " + IJ.d2s(turnContinuity, 2) + ")";
		if (Double.isNaN(maxLength))
			return "ridge detection: the maximum filament length is not a number (0 = unlimited)";
		if (maxLength > 0.0 && maxLength < minLength)	// lengthFits would keep no object
			return "ridge detection: the maximum filament length (" + Numbers.exact(maxLength, 1) + " px) is below the minimum ("
					+ Numbers.exact(minLength, 1) + " px), so every filament would be removed - set the maximum above the"
					+ " minimum, or 0 for no maximum";
		if (!(zProfileSmoothing >= 0.0))
			return "ridge detection: the z-profile smoothing must be 0 (automatic) or above (got " + IJ.d2s(zProfileSmoothing, 2) + ")";
		
		/*	Values the user set by hand are checked here, before the run. Derived values cannot be wrong in
		 *	these ways; set by hand, a sigma of 0 or a lower threshold above the upper ran without a word, and an upper
		 *	threshold of about 0 was refused only during processing (and called derived). */
		if (advancedOverride && !(sigma >= 0.4))	// the line detector's lower limit: below it, it shows an error for every plane
			return "ridge detection: the sigma you set must be at least 0.4, the smallest the line detector accepts (got "
					+ IJ.d2s(sigma, 4) + ")";
		if (advancedOverride && !(upperThreshold > 1e-6))
			return "ridge detection: the upper threshold you set is about 0 or below (got " + IJ.d2s(upperThreshold, 6)
					+ ") - the detector would trace noise and might not finish";
		if (advancedOverride && !(lowerThreshold >= 0.0 && lowerThreshold <= upperThreshold))
			return "ridge detection: the lower threshold you set must lie between 0 and the upper threshold (got lower "
					+ IJ.d2s(lowerThreshold, 4) + ", upper " + IJ.d2s(upperThreshold, 4) + ")";
		return null;
	}

	/**
	 * Refuse parameter combinations that cannot work for this channel: first the settings-only checks
	 * (settingsRejectionReason), then the ones that need the channel's statistics.
	 *
	 * The contrast check is in CONTRAST units (which match MAD) and only applies when MAD > 0, because a
	 * MAD-anchored guard is degenerate on background-free data (MAD = 0) and would never fire there. It
	 * must not compare against upperThreshold, which lives in SECOND-DERIVATIVE units, not intensity. The
	 * guard that actually catches a runaway detection is RidgeSegmenter.LINE_CAP_DIVISOR, anchored on the
	 * failure mode (too many Line objects for the heap) rather than on any statistic.
	 *
	 * @return null when acceptable, otherwise the reason to report and abort with.
	 */
	public String rejectionReason(double madOfChannel) {
		String s = settingsRejectionReason();
		if (s != null) return s;
		if (Double.isNaN(upperThreshold))	// the signal range is not a number (e.g. voxels that are not a number or infinite)
			return "ridge detection: no threshold can be derived, since the channel's signal range is not a number "
					+ "(e.g. voxels that are not a number or infinite after the preprocessing). Check the channel and its "
					+ "preprocessing, or set the thresholds by hand ('Show advanced settings'; in a macro "
					+ "c<n>-ridge-sigma=, c<n>-ridge-upper= and c<n>-ridge-lower= together, c<n>-exp-ridge-... for ridge seeds)";
		if (!(upperThreshold > 0.0))	// the signal range (99.9th percentile - median; dark lines: median - 0.1st percentile) is 0; the sensitivity only scales it
			return "ridge detection: no threshold can be derived, since at most 0.1 % of the channel's voxels lie "
					+ (darkLine ? "below" : "above") + " its median. Usual causes: the channel carries no signal, or Subtract Background was used without a "
					+ "pre-blur, which leaves almost all voxels at 0. If the channel carries signal, add a pre-blur "
					+ "(e.g. 2), or set the thresholds by hand ('Show advanced settings'; in a macro c<n>-ridge-sigma=, "
					+ "c<n>-ridge-upper= and c<n>-ridge-lower= together, c<n>-exp-ridge-... for ridge seeds). A higher "
					+ "contrast sensitivity does not help, since it scales a signal range of 0";
		if (!advancedOverride && madOfChannel > 0.0 && contrastHigh < 2.0 * madOfChannel)
			return "ridge detection: the line contrast this would look for (" + IJ.d2s(contrastHigh, 2)
					+ ") is below twice the channel noise level (" + IJ.d2s(2.0 * madOfChannel, 2)
					+ ") - raise 'contrast sensitivity', or the detector may trace noise";
		return null;
	}

	// ------------------------------------------------------------------ dialog

	/** The wiki page behind the dialogs' Help button. */
	public static final String HELP_URL = "https://github.com/hansenjn/CiliaQ/wiki/Ridge-detection-in-CiliaQ-Preparator";

	/** Creates an independent copy (every field is a number, a boolean or a String). Used for the seed tool's
	 *  ridge seeds, so deriving the detector values for one image does not change the stored settings. */
	public RidgeSettings copy() {
		try {
			return (RidgeSettings) super.clone();
		} catch (CloneNotSupportedException e) {
			throw new IllegalStateException(e);
		}
	}
	
	/**
	 * The ridge detection dialog. ImageJ's GenericDialog does not scroll, so the dialog is kept compact (two fields per
	 * row, the rule switches as one checkbox row, help in one line per section and behind the Help button); the advanced
	 * values are on a second dialog, opened only when "Show advanced settings" is ticked. Macro runs never show either:
	 * the Preparator reads macro options itself (readSettingsFromMacroString), so these labels are not macro keys.
	 */
	public static RidgeSettings initByGD(String task) throws Exception {
		final RidgeSettings inst = new RidgeSettings();
		final java.awt.Font heading = ciliaQ_Prep_jnh.CiliaQPrepMain.HEADING_FONT,
				sub = ciliaQ_Prep_jnh.CiliaQPrepMain.SUB_HEADING_FONT,
				help = ciliaQ_Prep_jnh.CiliaQPrepMain.INSTRUCTIONS_FONT;

		final GenericDialog gd = new GenericDialog(pluginName + ", version " + pluginVersion + " - ridge detection settings");
		gd.setInsets(0, 0, 0);
		gd.addMessage("Ridge detection (Steger line detector for filaments) - Settings for " + task, heading);

		gd.setInsets(0, 0, 0); gd.addMessage("----- Simple detector settings -----", sub);

		gd.setInsets(0, 5, 0); gd.addNumericField("Expected filament width in preprocessed image (px)", inst.lineWidth, 2);
		gd.setInsets(0, 5, 0); gd.addNumericField("Contrast sensitivity (higher = stricter = fewer lines)", inst.sensitivity, 2);
		gd.setInsets(0, 25, 0); gd.addMessage("Default 8 suits sparse cilia in noisy images. Lower it for clean, high-contrast or densely packed cilia"
				+ "\n(in a test on different image and cilia types, good values were 0.09 to 16, by data type and resolution).", help);
		gd.setInsets(0, 5, 0); gd.addNumericField("Min. filament length (px) - below the shortest real filament (z-stacks: post fork trim)", inst.minLength, 1);
		gd.setInsets(0, 5, 0); gd.addCheckbox("Resolve crossings - trace filaments through crossings instead of ending there", inst.resolveCrossings);
		gd.setInsets(0, 5, 0); gd.addMessage("(On z-stacks, resolve crossings applies to the classic method only; in-focus: resolves always; 3D: own pairing method)", help);		
		
		gd.setInsets(0, 0, 0); gd.addMessage("----- Z-stacks -----", sub);
		
		gd.setInsets(0, 0, 0); gd.addChoice("Z method", Z_METHODS, inst.zMethod);
		gd.setInsets(0, 0, 0); gd.addMessage("Classic: 2D image or every plane traced separately; In-focus: detect each filament x,y point only where sharpest in z."
			    					+ "\n3D: keep filaments separate when overlapping in x,y but far in z (in-focus does not).", help);
		
		gd.setInsets(0, 0, 0); gd.addMessage("----- Clean-up detected ridges (separate, remove defocus copies, etc.) -----", sub);
		
		gd.setInsets(0, 5, 0); gd.addCheckbox("1 Copy rule - remove defocused artefacts (for in-focus / 3D)  --> brightness ratio | reach (widths)", inst.copyRule);
		gd.addToSameRow(); gd.addNumericField("", inst.copyRatio, 1);
		gd.addToSameRow(); gd.addNumericField("|", inst.copyReach, 1);
		
		gd.setInsets(0, 5, 0); gd.addCheckbox("2 Kink rule - cut a filament at sharp bend (two filaments connecting)  --> Min angle of kink (degrees)", inst.kinkRule);
		gd.addToSameRow(); gd.addNumericField("", inst.kinkAngle, 0);
		
		gd.setInsets(0,5,0); gd.addCheckbox("3 Branch rule - keep a filament ending on another's side separate", inst.branchRule);
		gd.setInsets(0,5,0); gd.addCheckbox("4 Crossing rule - keep filaments that cross separate", inst.crossingRule);
		gd.setInsets(0,5,0); gd.addCheckbox("5 Parallel rule - split filaments running closely side by side", inst.parallelRule);
		gd.setInsets(0,30,0); gd.addCheckbox("--> Turn release - keep a folded filament as one (in parallel rule)", inst.turnRelease);
		
		gd.setInsets(0,0,0); gd.addChoice("     6 Short pieces (<2*width & adjacent)", SHORT_CHOICES, inst.shortPieces);
		gd.setInsets(0,5,0); gd.addNumericField("7 Trim forks at filament ends (width; 0 = off; z-stacks: in-focus/3D)", inst.trimForks, 1);
		
		gd.setInsets(0, 0, 0); gd.addMessage("----- Advanced -----", sub);
		gd.setInsets(0, 0, 0);
		gd.addCheckbox("Show advanced settings (sigma, thresholds, detector switches, z profile, turn release)", false);
		gd.addHelp(HELP_URL);
		gd.showDialog();
		
		if (gd.wasCanceled()) {
			throw new Exception("Ridge detection settings dialog cancelled");
		}

		// read back in the order the fields were added, per kind
		inst.lineWidth = gd.getNextNumber();
		inst.sensitivity = gd.getNextNumber();
		inst.minLength = gd.getNextNumber();
		inst.resolveCrossings = gd.getNextBoolean();

		inst.zMethod = gd.getNextChoice();

		inst.copyRule = gd.getNextBoolean();
		inst.copyRatio = gd.getNextNumber();
		inst.copyReach = gd.getNextNumber();
		
		inst.kinkRule = gd.getNextBoolean();
		inst.kinkAngle = gd.getNextNumber();
		
		inst.branchRule = gd.getNextBoolean();
		inst.crossingRule = gd.getNextBoolean();
		inst.parallelRule = gd.getNextBoolean();
		inst.turnRelease = gd.getNextBoolean();
		
		inst.shortPieces = gd.getNextChoice();
		inst.trimForks = gd.getNextNumber();

		boolean showAdvanced = gd.getNextBoolean();
		
		// Check for a number field with no number, e.g. "5,5"
		String invalid = ciliaQ_Prep_jnh.CiliaQPrepMain.invalidNumberMessage(gd);
		if (invalid != null) {
			throw new ciliaQ_Prep_jnh.SettingsRejectedException(invalid);		
		}
		
		if (showAdvanced) advancedByGD(inst);
		return inst;
	}

	/**
	 * The second dialog: the advanced values. Sigma and the thresholds are pre-filled with what the simple settings
	 * derive (on a 0-255 range, as a guide, the same for bright and dark lines; processing derives them from each
	 * channel); a value edited away from that counts as an override. Cancel keeps the defaults and goes on.
	 */
	static void advancedByGD(final RidgeSettings inst) throws ciliaQ_Prep_jnh.SettingsRejectedException {
		final RidgeSettings preview = derivedPreview(inst.lineWidth, inst.sensitivity);
		final GenericDialog gd = new GenericDialog(pluginName + " - ridge detection: advanced settings");
		final java.awt.Font sub = ciliaQ_Prep_jnh.CiliaQPrepMain.SUB_HEADING_FONT, help = ciliaQ_Prep_jnh.CiliaQPrepMain.INSTRUCTIONS_FONT;
		gd.setInsets(0, 0, 0);
		gd.addMessage("--- Steger detector (derived from the simple settings; edit to override) ---", sub);
		gd.addNumericField("Sigma", preview.sigma, 3);
		gd.addToSameRow();
		gd.addNumericField("Upper threshold", preview.upperThreshold, 3);
		gd.addToSameRow();
		gd.addNumericField("Lower threshold", preview.lowerThreshold, 3);
		gd.setInsets(0, 0, 0);
		gd.addMessage("Editing any of these three fixes all three. The pre-filled values assume a 0-255 range; processing derives them per channel.",
				help);
		gd.addNumericField("Maximum filament length (px, 0 = unlimited)", inst.maxLength, 1);
		gd.setInsets(5, 20, 0);
		gd.addCheckboxGroup(1, 4, new String[] { "Dark line", "Correct position", "Estimate width", "Extend line" },
				new boolean[] { inst.darkLine, inst.correctPosition, inst.estimateWidth, inst.extendLine });
		gd.setInsets(0, 20, 0);
		gd.addMessage("'Correct position' works only with 'Estimate width' on - See Help.", help);
		gd.setInsets(10, 0, 0);
		gd.addMessage("--- In-focus and 3D ---", sub);
		gd.addNumericField("Z-profile smoothing (px, 0 = automatic)", inst.zProfileSmoothing, 2);
		gd.setInsets(-3, 20, 0);
		gd.addMessage("Smoothing of each point's intensity profile through z; automatic = the sigma of the width.", help);
		gd.setInsets(10, 0, 0);
		gd.addMessage("--- Turn release (parallel rule) ---", sub);
		gd.addNumericField("Angle (degrees)", inst.turnAngle, 0);
		gd.addToSameRow();
		gd.addNumericField("Tangent (line widths)", inst.turnTangent, 1);
		gd.addToSameRow();
		gd.addNumericField("Continuity (0-1)", inst.turnContinuity, 2);
		
		gd.addHelp(HELP_URL);		
		gd.showDialog();
		
		if (gd.wasCanceled()) return;	// keep the defaults

		double sigmaTyped = gd.getNextNumber(), upperTyped = gd.getNextNumber(), lowerTyped = gd.getNextNumber();
		inst.maxLength = gd.getNextNumber();
		inst.zProfileSmoothing = gd.getNextNumber();
		inst.turnAngle = gd.getNextNumber();
		inst.turnTangent = gd.getNextNumber();
		inst.turnContinuity = gd.getNextNumber();
		inst.darkLine = gd.getNextBoolean();
		inst.correctPosition = gd.getNextBoolean();
		inst.estimateWidth = gd.getNextBoolean();
		inst.extendLine = gd.getNextBoolean();
		
		// Check for a number field with no number, e.g. "5,5"
		String invalid = ciliaQ_Prep_jnh.CiliaQPrepMain.invalidNumberMessage(gd);
		if (invalid != null) {
			throw new ciliaQ_Prep_jnh.SettingsRejectedException(invalid);
		}

		/* An advanced value counts as an override only if it differs from what the simple settings derive, so a field that
		 * was only pre-filled is not mistaken for one. */
		RidgeSettings p = derivedPreview(inst.lineWidth, inst.sensitivity);
		if (Math.abs(sigmaTyped - p.sigma) > 1e-4 || Math.abs(upperTyped - p.upperThreshold) > 1e-4 || Math.abs(lowerTyped - p.lowerThreshold) > 1e-4) {
			inst.advancedOverride = true;
			inst.sigma = sigmaTyped;
			inst.upperThreshold = upperTyped;
			inst.lowerThreshold = lowerTyped;
		}
	}

	/** sigma and thresholds as the simple settings derive them on a 0-255 range (the dialogs' guide values;
	 *	the same for bright and dark lines) */
	static RidgeSettings derivedPreview(double lineWidth, double sensitivity) {
		RidgeSettings p = new RidgeSettings();
		p.lineWidth = lineWidth;
		p.sensitivity = sensitivity;
		p.deriveFromRange(255.0);
		return p;
	}

	// ------------------------------------------------------------------ reporting

	/** Tab-indented lines for _CQP.txt, matching how the rest of the Preparator reports settings. */
	public String report() {
		StringBuilder sb = new StringBuilder();
		sb.append("	Ridge detection settings:\n");
		sb.append("		Expected filament width (px)	").append(Numbers.exact(lineWidth, 2)).append("\n");
		sb.append("		Contrast sensitivity	").append(Numbers.exact(sensitivity, 3)).append("\n");
		sb.append("		Minimum filament length (px)	").append(Numbers.exact(minLength, 1)).append("\n");
		sb.append("		Maximum filament length (px)	")
				.append(maxLength <= 0 ? "unlimited" : Numbers.exact(maxLength, 1)).append("\n");
		sb.append("		Resolve crossings	").append(resolveCrossings).append("\n");
		sb.append("		Z method	").append(zMethod).append("\n");
		sb.append("		Copy rule	").append(copyRule).append("\n");
		sb.append("		Copy brightness ratio	").append(Numbers.exact(copyRatio, 2)).append("\n");
		sb.append("		Copy reach (line widths)	").append(Numbers.exact(copyReach, 2)).append("\n");
		sb.append("		Kink rule	").append(kinkRule).append("\n");
		sb.append("		Kink angle (degrees)	").append(Numbers.exact(kinkAngle, 1)).append("\n");
		sb.append("		Branch rule	").append(branchRule).append("\n");
		sb.append("		Short pieces	").append(shortPieces).append("\n");
		sb.append("		Trim forks at filament ends (line widths)	").append(Numbers.exact(trimForks, 2)).append("\n");
		sb.append("		Crossing rule	").append(crossingRule).append("\n");
		sb.append("		Parallel rule	").append(parallelRule).append("\n");
		sb.append("		Turn release	").append(turnRelease).append("\n");
		/*
		 * The five Steger values below are DERIVED from the image (deriveFrom) unless the user
		 * overrode them. report() is called from two places at different times:
		 *   - the settings section of the metadata file, written BEFORE any channel is segmented;
		 *   - the per-channel processing log, written AFTER deriveFrom for that channel.
		 * In the first case they are all still zero, and printing "Upper threshold 0.0000" there would
		 * state a value that was never used. So print them only once they exist.
		 */
		if(isDerived()) {
			// Values set by hand are read back, so exact; derived values are information only
			sb.append("		Sigma	").append((advancedOverride ? Numbers.exact(sigma, 4) : IJ.d2s(sigma, 4))).append("\n");
			sb.append("		Upper threshold	").append((advancedOverride ? Numbers.exact(upperThreshold, 4) : IJ.d2s(upperThreshold, 4))).append("\n");
			sb.append("		Lower threshold	").append((advancedOverride ? Numbers.exact(lowerThreshold, 4) : IJ.d2s(lowerThreshold, 4))).append("\n");
			if (!advancedOverride) {	// with overridden values deriveFromRange returns at once, so no contrast was used
				sb.append("		High contrast	").append(IJ.d2s(contrastHigh, 3)).append("\n");
				sb.append("		Low contrast	").append(IJ.d2s(contrastLow, 3)).append("\n");
			}
		} else {
			sb.append("		Sigma / thresholds / contrasts	")
					.append("derived from the image intensities of each channel during processing\n");
		}
		sb.append("		Advanced values overridden by user	").append(advancedOverride).append("\n");
		sb.append("		Dark line	").append(darkLine).append("\n");
		sb.append("		Correct position	").append(correctPosition).append("\n");
		sb.append("		Estimate width	").append(estimateWidth).append("\n");
		sb.append("		Extend line	").append(extendLine).append("\n");
		sb.append("		Z-profile smoothing (px, 0 = automatic)	").append(Numbers.exact(zProfileSmoothing, 3)).append("\n");
		if (zProfileSmoothing <= 0)	// information only, not read back: the value the automatic setting used
			sb.append("		Z-profile smoothing in use (px)	").append(IJ.d2s(effectiveZProfileSmoothing(), 3)).append("\n");
		sb.append("		Turn release angle (degrees)	").append(Numbers.exact(turnAngle, 1)).append("\n");
		sb.append("		Turn release tangent (line widths)	").append(Numbers.exact(turnTangent, 2)).append("\n");
		sb.append("		Turn release continuity	").append(Numbers.exact(turnContinuity, 3)).append("\n");
		return sb.toString();
	}
}
