package ciliaQ_Prep_jnh;
/** ===============================================================================
* CiliaQ_Preparator Version 0.2.1
* 
* This program is free software; you can redistribute it and/or
* modify it under the terms of the GNU General Public License
* as published by the Free Software Foundation (http://www.gnu.org/licenses/gpl.txt )
* 
* This program is distributed in the hope that it will be useful,
* but WITHOUT ANY WARRANTY; without even the implied warranty of
* MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
* GNU General Public License for more details.
* 
* Copyright (C) Jan Niklas Hansen
* Date: September 29, 2019 (This Version: December 14, 2026)
* 
* For any questions please feel free to contact me (jan.hansen@uni-bonn.de).
* =============================================================================== */

import java.awt.*;
import java.awt.event.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.*;
import java.text.*;
import javax.swing.UIManager;
import java.awt.GraphicsEnvironment;

import ij.*;
import ij.gui.*;
import ij.io.*;
import ij.measure.*;
import ij.plugin.*;
import ij.process.LUT;
import ij.plugin.frame.Recorder;
import ij.process.AutoThresholder.Method;

import loci.plugins.BF;
import loci.plugins.in.ImporterOptions;

import ciliaQ_Prep_jnh.canny3d_thresholder.ProcessSettings;
import ciliaQ_Prep_jnh.CiliaQPrepStatistics.SignalRange;
import ciliaQ_Prep_jnh.CiliaQPrepStatistics.Numbers;

public class CiliaQPrepMain implements PlugIn, Measurements {
	//Name variables
	public static final String PLUGIN_NAME = "CiliaQ Preparator";
	public static final String PLUGIN_VERSION = "0.2.1";

	/**
	 * Below this ratio of raw signal range to noise (CiliaQPrepStatistics.rawSignalToNoise),
	 * ridge detection and the ridge seeds warn that derived thresholds may follow the noise.
	 * 
	 * In an internal test: Pure noise gives about 3 to 6; on real images with filaments the ratio was 35 or more,
	 * also with only one filament left or with all of them painted over (the background holds more than noise).
	 * Gain and offset cancel out of the ratio, so one value serves every image.
	 */
	static final double MIN_SIGNAL_TO_NOISE = 15.0;
	
	//Fix fonts
	public static final Font SUPER_HEADING_FONT = new Font("Sansserif", Font.BOLD, 16);
	public static final Font HEADING_FONT = new Font("Sansserif", Font.BOLD, 14);
	public static final Font SUB_HEADING_FONT = new Font("Sansserif", Font.BOLD, 12);
	public static final Font TEXT_FONT = new Font("Sansserif", Font.PLAIN, 12);
	public static final Font INSTRUCTIONS_FONT = new Font("Sansserif", Font.ITALIC, 12);
	public static final Font ROI_FONT = new Font("Sansserif", Font.PLAIN, 12);
	
	DecimalFormat df6 = new DecimalFormat("#0.000000", reportSymbols(Locale.getDefault(Locale.Category.FORMAT)));	// New in V0.2.1: reportSymbols
	DecimalFormat df3 = new DecimalFormat("#0.000", reportSymbols(Locale.getDefault(Locale.Category.FORMAT)));
	DecimalFormat df0 = new DecimalFormat("#0", reportSymbols(Locale.getDefault(Locale.Category.FORMAT)));

	/** New in V0.2.1: the number symbols of a locale, with NaN and infinity written as "NaN" and "Infinity". Java's own
	 *  symbols for them (U+FFFD, the replacement character, and the infinity sign) are not ASCII: NaN showed as a
	 *  replacement character in the report, and on Windows the infinity sign cannot be written at all. */
	static DecimalFormatSymbols reportSymbols(Locale locale){
		DecimalFormatSymbols s = new DecimalFormatSymbols(locale);
		s.setNaN("NaN");
		s.setInfinity("Infinity");
		return s;
	}

	/** New in V0.2.1: the number format of the report and its symbols (one of nrFormats), as read from a settings file. */
	void setNumberFormat(String format){
		ChosenNumberFormat = format;
		Locale l = format.equals(nrFormats [1]) ? Locale.GERMANY : Locale.US;
		df6.setDecimalFormatSymbols(reportSymbols(l));
		df3.setDecimalFormatSymbols(reportSymbols(l));
		df0.setDecimalFormatSymbols(reportSymbols(l));
	}
	
	static SimpleDateFormat NameDateFormatter = new SimpleDateFormat("yyMMdd_HHmmss");
	static SimpleDateFormat FullDateFormatter = new SimpleDateFormat("yyyy-MM-dd	HH:mm:ss");
	static SimpleDateFormat FullDateFormatter2 = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
		
	//Progress Dialog
	ProgressReporter progress;	
	boolean showGUIs = true;	// False under --headless or in a macro to suppress dialogs and switch to IJ.log.
	boolean processingDone = false;	
	boolean continueProcessing = true;
	
	//-----------------define params for Dialog-----------------
	static final String[] taskVariant = {"active image in FIJI","multiple images (open multi-task manager)", "all images open in FIJI"};
	String selectedTaskVariant = taskVariant[1];
	int tasks = 1;
	
	final static String[] settingsMethod = {"manually enter preferences", "load preferences from existing CiliaQ Preparator metadata file"};	
	String selectedSettingsVariant = settingsMethod [0];
	
	int nChannels = 1;
	int [] channelIDs = new int [] {1,2,3};
	
	public static final String STACK_POOLED = "apply threshold determined in the stack histogram";
	public static final String STACK_MIP =
			"apply threshold determined in a maximum-intensity-projection";
	public static final String STACK_PER_SLICE = "apply a separate threshold for each slice";
	public static final String STACK_NO_STACK = "input image is no stack";
	final static String[] stackMethod = { STACK_POOLED, STACK_MIP, STACK_PER_SLICE, STACK_NO_STACK };
	
	/**	@return the current label for a saved one, or null if it matches nothing. */
	static String matchStackMethod(String line){
		for(int i = 0; i < stackMethod.length; i++){
			if(line.contains(stackMethod [i]))	return stackMethod [i];
		}
		return null;
	}
	
	String chosenStackMethods [] = new String [] {STACK_MIP, STACK_MIP, STACK_MIP};

	/**	Introduced in V0.2.1: 2D median pre-filter, applied BEFORE the first Gaussian.
	 *	Radius in PIXELS. Default 1 = a 3x3 neighbourhood*/
	boolean medianFilter [] = new boolean [] {false, false, false};
	double medianRadius [] = new double [] {1.0, 1.0, 1.0};
	
	/**
	 * Gaussian blur applied BEFORE background subtraction/division.
	 * Introduced in V0.2.0, because we practically identified this to be helpful in many cases.
	 */
	boolean preBlur [] = new boolean [] {false,false,false};
	double preBlurRadius [] = new double [] {2.0, 2.0, 2.0};
	
	boolean subtractBackground [] = new boolean [] {false, false, false};
	boolean divideBackground [] = new boolean [] {false, false, false};
	boolean includeDuplicateChannel [] = new boolean [] {true,true,true};
	double subtractBGRadius [] = new double [] {10.0, 10.0, 10.0};
	double divideBGRadius [] = new double [] {3.0, 3.0, 3.0};
	
	/**
	 * Gaussian blur applied AFTER background subtraction/division.
	 * Like every other preprocessing step this affects the segmentation only - the saved
	 * intensities are the original ones.
	 */
	boolean additionalBlur [] = new boolean [] {false,false,false};
	double additionalBlurRadius [] = new double [] {0.5, 0.5, 0.5};
	
	boolean separateTimesteps [] = new boolean [] {false, false, false};
	
	// New in V0.2.1: auto thresholds from the full 16-bit histogram:
	boolean histogram16bit [] = new boolean [] {false, false, false};
	String lastFallbackNote = null;	// For the last "no threshold on the full 16-bit histogram" note, once per channel and image
	
	//New methods in v0.2.1:
	public static final String RIDGE_DETECTION = "RIDGE DETECTION (filaments)";
	public static final String SPOT_DETECTION = "SPOT DETECTION (LoG/DoG)";
	public static final String EXPANSION_SEEDS = "EXPANSION from seeds (labels)";
	String [] algorithm = {"Default", "IJ_IsoData", "Huang", "Intermodes", "IsoData", "Li", "MaxEntropy", "Mean", 
			"MinError", "Minimum", "Moments", "Otsu", "Percentile", "RenyiEntropy", "Shanbhag", "Triangle", 
			"Yen", "CANNY 3D", "CUSTOM threshold", "HYSTERESIS threshold",
			RIDGE_DETECTION,
			SPOT_DETECTION,
			EXPANSION_SEEDS,
			ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.GLOBAL,
			ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL,
			ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME};
	
	String chosenAlgorithms [] = new String [] {"RenyiEntropy","RenyiEntropy","RenyiEntropy"};
	double customThr [] = new double [] {0.0, 0.0, 0.0};
	
	String [] hystAlgorithms = {"CUSTOM threshold", "Default", "IJ_IsoData", "Huang", "Intermodes", "IsoData", "Li", "MaxEntropy", "Mean", 
			"MinError", "Minimum", "Moments", "Otsu", "Percentile", "RenyiEntropy", "Shanbhag", "Triangle", 
			"Yen"};
	double customLowThr [] = new double [] {0.0, 0.0, 0.0};
	double customHighThr [] = new double [] {0.0, 0.0, 0.0};
	String chosenLowAlg [] = new String [] {"Triangle","Triangle","Triangle"};
	String chosenHighAlg [] = new String [] {"Otsu","Otsu","Otsu"};
	
	static final String[] outputVariant = {"save as filename + suffix 'CQP'", "save as filename + suffix 'CQP' + date"};
	String chosenOutputName = outputVariant[0];
	
	static final String[] intensityVariant = {"Keep intensities above threshold (creates a background-removed image)",
			"Set intensities above thresholds to maximum possible intensity value (creates a binary image)",
			"Set intensities above thresholds to max unless 0 after preprocessing (creates a binary image)"};	// New in V0.2.1
	boolean keepIntensities = true; // New in V0.2.1: back to true, since used to be default style before v0.2.0
	
	/**	New in V0.2.1: the third segmentation style: binary, and a voxel that is 0 or NaN after preprocessing stays
	 *	background whatever the threshold (staysBackground). */
	boolean zeroStaysBackground = false;

	String chosenImageStyle = intensityVariant[0];
	
	static final String[] nrFormats = {"US (0.00...)", "Germany (0,00...)"};
	String ChosenNumberFormat = nrFormats[0];
	
	ProcessSettings cannySettings [];
	
	// Per-channel settings for new methods introduced in V0.2.1:
	ciliaQ_Prep_jnh.ridge_detection.RidgeSettings ridgeSettings [];
	ciliaQ_Prep_jnh.spot_detection.SpotSettings spotSettings [];
	ciliaQ_Prep_jnh.expansion.ExpansionSettings expansionSettings [];
	ciliaQ_Prep_jnh.fraction_threshold.FractionSettings fractionSettings [];
	ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings phansalkarSettings [];

	/**	Macro values that were not recognised, collected while reading and reported once the run starts, added in V0.2.1 */
	java.util.ArrayList<String> macroWarnings;
	
	/** set by warnOlderVersion when the settings come from an earlier version, added in V0.2.1 */
	String olderVersionNote = null;	

	/**	New V0.2.1: what validateSettings found, one short line per problem. ALL problems are collected and then shown
	 *	together (showCheckResults), so one attempt shows every setting that needs changing. */
	java.util.ArrayList<String> checkErrors = new java.util.ArrayList<String>();
	java.util.ArrayList<String> checkWarnings = new java.util.ArrayList<String>();
	
	/**
	 *	New from V0.2.1 on: Per-channel counters for the ZERO-INTENSITY LOSS warning.
	 *	What this refers to:
	 *	A voxel can pass the threshold and still be written as 0. The threshold is applied to the
	 *	PREPROCESSED channel while "keep intensities" writes the ORIGINAL value, so wherever a blur or a
	 *	background division has extended the mask over background that is exactly 0, the output is 0 -
	 *	and CiliaQ treats only voxels > 0 as foreground, so it sees a smaller object than the
	 *	segmentation found.
	 */
	long maskVoxelCount [];
	long zeroIntensityVoxelCount [];
	long infiniteVoxelCount [];	// after preprocessing
	int currentChannelIndex = -1;
	
	/**
	 * New from V0.2.1 on: Ridge-detection labels waiting to be written, [channel index][frame].
	 */
	ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.Result pendingRidgeLabels [][];
	int pendingRidgeChannel [];

	/**
	 * New from V0.2.1 on: Expansion labels waiting to be written, [channel index][frame][voxel], flat in
	 * (z * height + y) * width + x order.
	 */
	int pendingExpansionLabels [][][];
	int pendingExpansionChannel [];
	int pendingExpansionMax [];
	
	// Settings for keeping computer on
	boolean keepAwake;
	Robot robo;
	
	/** Avoiding dual run of CiliaQ Preparator in same FIJI for safety.
	 *	True while a CiliaQ Preparator run is executing in this JVM. This avoids a second concurrent
	 *  run in the same Fiji, preventing any possible collision of two runs sharing variables or
	 *  methods. E.g., Fiji would share the static Line.idCounter of the ridge detector (and other static
	 *  state), making both runs' ridge results non-reproducible and potentially interleaving the
	 *  counter reset. Also other downstream methods like the 3D ImageJ Suite could collide.*/
	private static volatile boolean runInProgress = false;

	/**	The ImageJ pref that holds the last version whose "What's new" dialog was silenced. */
	static final String WHATS_NEW_PREF = "ciliaQPrep.whatsNewSeen";
	static final String RELEASE_URL = "https://github.com/hansenjn/CiliaQ_Preparator/releases/tag/v" + PLUGIN_VERSION;
	static final String WHATS_NEW_TEXT =
			"New segmentation methods:\n"
			+ "  - RIDGE DETECTION (filaments, e.g. cilia): one label per filament, touching filaments stay apart\n"
			+ "  - SPOT DETECTION (dots, e.g. basal bodies), with a minimum spot contrast and range of accepted width\n"
			+ "  - EXPANSION from seeds (e.g., RIDGEs / SPOTs): touching objects as labels\n"
			+ "  - FRACTION of the intensity range to automatically determine an intensity threshold for segmentation\n"
			+ "  - PHANSALKAR local threshold and LOCAL FRACTION of the intensity range\n"
			+ "\n"
			+ "New options:\n"
			+ "  - A median filter as the first preprocessing step\n"
			+ "  - Stack handling per slice\n"
			+ "  - Binary output that keeps voxels of 0 after preprocessing out of the mask (e.g. a zero background)\n"
			+ "  - Automatic thresholds from the full 16-bit histogram (advanced setting)\n"
			+ "\n"
			+ "Output and macros:\n"
			+ "  - Segmented channels (with and without labels) are marked for CiliaQ v0.2.2, which reads the mark\n"
			+ "  - Each report ends with the notes and errors of its image; a failing image no longer ends a batch\n"
			+ "  - Macros: write c1-duplicate or c1-no-duplicate (a macro with neither keeps no copy)\n"
			+ "  - Flags accept =true / =false; choices are read regardless of case\n"
			+ "  - Settings files and recorded macros keep every value exactly\n"
			+ "  - Settings files of earlier versions load with a note: do not merge results with earlier versions\n"
			+ "\n"
			+ "Fixed:\n"
			+ "  - 'Threshold every time step independently' applies to every method. Canny 3D without it pools its\n"
			+ "    thresholds over the time steps (before: per time step; older settings files load it ticked).\n"
			+ "  - Canny 3D thresholds of type 'Custom Value' are applied and recorded.\n"
			+ "  - The maximum projection of a 32-bit channel keeps negative values (they were set to 0 before).\n"
			+ "  - Thresholds per slice, of the maximum projection (default) and of 2D images are as in ImageJ's\n"
			+ "    Threshold dialog; earlier versions gave one histogram bin lower in ImageJ 1.54g and later.\n"
			+ "    Voxels that are not a number (NaN) or infinite no longer distort threshold algorithms;\n"
			+ "    voxels that are not a number pass no threshold.\n"
			+ "  - Canny 3D refuses a channel with voxels that are not a number or infinite: the image is skipped\n"
			+ "    (before, the Canny-segmentation produced an empty channel in this case).\n"
			+ "  - Images of one run no longer overwrite each other's outputs (series of open files: _s1, _s2, ...).\n"
			+ "\n"
			+ "Help:\n"
			+ "  - The Help buttons of the method dialogs open their pages in the CiliaQ wiki.";

	/**	True if the dialog of this version has not been silenced: the pref holds another version, or none. */
	static boolean whatsNewDue(String seenVersion){
		return seenVersion == null || !seenVersion.equals(PLUGIN_VERSION);
	}

	/**	Shows the "What's new" dialog once per version (dialog runs only, see run()). */
	private static void showWhatsNew(){
		if(!whatsNewDue(Prefs.get(WHATS_NEW_PREF, null)))	return;
		GenericDialog gd = new GenericDialog(PLUGIN_NAME + " v" + PLUGIN_VERSION + " - What's new");
		gd.setInsets(0,0,0);	gd.addMessage("What's new in " + PLUGIN_NAME + " v" + PLUGIN_VERSION, HEADING_FONT);
		gd.setInsets(5,0,0);	gd.addTextAreas(WHATS_NEW_TEXT + "SCROLLBARS_BOTH", null, 22, 80);	// both scroll bars (GenericDialog strips the word)
		gd.getTextArea1().setEditable(false);
		gd.setInsets(5,0,0);	gd.addMessage("All changes, and how to install another version: Click 'Release notes' button below.", INSTRUCTIONS_FONT);
		gd.setInsets(5,0,0);	gd.addCheckbox("Do not show this again until the next update", false);
		gd.addHelp(RELEASE_URL);
		gd.setHelpLabel("Release notes");
		gd.hideCancelButton();
		gd.showDialog();
		if(gd.getNextBoolean()){
			Prefs.set(WHATS_NEW_PREF, PLUGIN_VERSION);
			Prefs.savePreferences();
		}
	}
	
public void run(String arg) {
	synchronized(CiliaQPrepMain.class){
		if(runInProgress){
			IJ.error(PLUGIN_NAME + " V" + PLUGIN_VERSION, "A " + PLUGIN_NAME + " run is already in progress in this Fiji."
				+ "\nPlease wait for it to finish before starting another or cancel and restart Fiji."
				+ "\nAlternatively, just duplicate your Fiji installation folder and start a completely independent, second Fiji"
				+ "\nto safely run multiple instances in parallel."
				+ "\n(Reason: Running two Preparators in the same Fiji could, e.g., make ridge-detection results non-reproducible,"
				+ "\nbecause the ridge detector keeps shared internal states.)");
			return;
		}
		runInProgress = true;
	}
	try {	
	
	
	//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&
	//-----------Eventually read settings from macro input------------------------
	//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&
	boolean showDialogs = true;
	boolean record = false;
	if(IJ.macroRunning() && Macro.getOptions() != null && Macro.getOptions().length() > 0){
		if(!readSettingsFromMacroString(Macro.getOptions())){
			return;
		}
		if(!validateSettings()){
			return;
		}
		showDialogs = false;
	}else if(GraphicsEnvironment.isHeadless()){
		IJ.log(PLUGIN_NAME + ": running headless but no macro options were given - nothing to do."
				+ " Pass settings=[/path/to/..._CQP.txt] or the c<n>- keys.");
		return;
	}

	if(showDialogs) {
		// New in V0.2.0
		if(Recorder.record){
			// The recorder cannot capture these dialogs, so it is suspended here.
			// Later we provide a custom call string.
			record = true;
			Recorder.record = false;
		}
		showWhatsNew();
		
		GenericDialog gd = new GenericDialog(PLUGIN_NAME + " on " + System.getProperty("os.name") + "");	
		//show Dialog-----------------------------------------------------------------
		//.setInsets(top, left, bottom)
		gd.setInsets(0,0,0);	gd.addMessage(PLUGIN_NAME + ", Version " + PLUGIN_VERSION + ", \u00a9 2019-2026 JN Hansen", SUPER_HEADING_FONT);
		gd.setInsets(5,0,0);	gd.addChoice("process ", taskVariant, selectedTaskVariant);
		gd.setInsets(0,0,0);	gd.addMessage("The plugin processes .tif images or calls a BioFormats plugin to open different formats."
				+ "\nThe BioFormats plugin is preinstalled in FIJI / can be manually installed to ImageJ.", INSTRUCTIONS_FONT);
		
		gd.setInsets(10,0,0);	gd.addChoice("Preferences: ", settingsMethod, selectedSettingsVariant);
		gd.setInsets(0,0,0);	gd.addMessage("Note: you may only load preferences from CiliaQ Preparator version v0.0.6 or higher.", INSTRUCTIONS_FONT);
		
		gd.setInsets(10,0,0);	gd.addMessage("GENERAL SETTINGS:", HEADING_FONT);	
		gd.setInsets(5,0,0);	gd.addChoice("Output image name: ", outputVariant, chosenOutputName);
		gd.setInsets(5,0,0);	gd.addChoice("output number format", nrFormats, nrFormats[0]);
		gd.setInsets(0,0,0);	gd.addMessage("Note: loaded preferences keep the number format saved in their file (from V0.2.1 on).", INSTRUCTIONS_FONT);
		gd.setInsets(5,0,0);	gd.addCheckbox("Keep computer awake during processing", keepAwake);
		
		gd.addHelp("https://github.com/hansenjn/ciliaq/");
		
		gd.showDialog();
		//show Dialog-----------------------------------------------------------------
	
		//read and process variables--------------------------------------------------
		selectedTaskVariant = gd.getNextChoice();
		selectedSettingsVariant = gd.getNextChoice();
		chosenOutputName = gd.getNextChoice();	
		ChosenNumberFormat = gd.getNextChoice();
		if(ChosenNumberFormat.equals(nrFormats[0])){ //US-Format
			df6.setDecimalFormatSymbols(reportSymbols(Locale.US));
			df3.setDecimalFormatSymbols(reportSymbols(Locale.US));
			df0.setDecimalFormatSymbols(reportSymbols(Locale.US));
		}else if (ChosenNumberFormat.equals(nrFormats[1])){
			df6.setDecimalFormatSymbols(reportSymbols(Locale.GERMANY));
			df3.setDecimalFormatSymbols(reportSymbols(Locale.GERMANY));
			df0.setDecimalFormatSymbols(reportSymbols(Locale.GERMANY));
		}
		keepAwake = gd.getNextBoolean();
		
		//read and process variables--------------------------------------------------
		if (gd.wasCanceled()) {
			if(record) Recorder.record = true;	// restore recorder before aborting
			return;
		}
				
		if(selectedSettingsVariant.equals(settingsMethod [0])){
			if(!enterSettings()) {
				if(record) Recorder.record = true;	// restore recorder before aborting
				return;
			}
			
			/*
			 *	SECONDARY SETTINGS DIALOGS, ONE PER CHANNEL, IN CHANNEL ORDER.
			 *
			 *	One loop for every method, so the dialogs come in the order of the channels.
			 */
			for(int i = 0; i < channelIDs.length; i++){
				String task = "channel " + (i+1) + " with channel nr " + channelIDs [i];
				String alg = chosenAlgorithms [i];
				try {
					if("CANNY 3D".equals(alg)){
						cannySettings [i] = ProcessSettings.initByGD(task);
					}else if(RIDGE_DETECTION.equals(alg)){
						ridgeSettings [i] = ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.initByGD(task);
					}else if(SPOT_DETECTION.equals(alg)){
						spotSettings [i] = ciliaQ_Prep_jnh.spot_detection.SpotSettings.initByGD(task);
					}else if(EXPANSION_SEEDS.equals(alg)){
						expansionSettings [i] = ciliaQ_Prep_jnh.expansion.ExpansionSettings.initByGD(task);
					}else if(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(alg)){
						fractionSettings [i] = ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.initByGD(
								task, ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL.equals(alg));
					}else if(ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(alg)){
						phansalkarSettings [i] = ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.initByGD(task);
					}else if("HYSTERESIS threshold".equals(alg)){
						/*	The only method NOT initialised through a settings class:
						 *	it fills four parallel arrays instead. */
						if(!requestHysteresisPrefs(task, i)){
							if(record) Recorder.record = true;	// restore recorder before aborting
							return;
						}
					}
				} catch (Exception e) {
					/*	Changed V0.2.1: every settings dialog throws an exception when it is cancelled ("... cancelled", Canny
					 *	"GD canceled by user") - that stays silent. Anything else was a real failure that ended the run
					 *	without a word; now it is shown. */
					if(e instanceof SettingsRejectedException){
						IJ.error(PLUGIN_NAME, "The settings for " + task + " were not accepted:\n" + e.getMessage());	// New in V0.2.1, e.g. a number field with no number
					}else if(e.getMessage() == null || !e.getMessage().toLowerCase().contains("cancel")){
						IJ.error(PLUGIN_NAME, "The settings dialog for " + task + " failed:\n" + e);
					}
					if(record) Recorder.record = true;	// restore recorder before aborting
					return;
				}
			}
		}else if(!importSettings()) {
			if(record) Recorder.record = true;	// restore recorder before aborting
			return;
		}
		
		//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&
		//---------------------end-GenericDialog-end----------------------------------
		//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&
		
		/*
		 * Check for input error
		 * */		
		if(!validateSettings()){
			if(record) Recorder.record = true;	// restore recorder before aborting
			return;
		}	
	}	// end of if(showDialogs)

	if(record){
		Recorder.record = true;
		if(Recorder.getInstance() != null){
			Recorder.setCommand(null);   // cancel ImageJ's auto-recorded menu command
		}
		Recorder.recordString("run(\"" + PLUGIN_NAME + " v" + PLUGIN_VERSION + "\", \"" + createRecordString() + "\");\n");
	}
	
	//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&
	//------------------------------ LOAD FILES ----------------------------------
	//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&		
	
	String name [] = {"",""};
	String dir [] = {"",""};
	ImagePlus allImps [] = new ImagePlus [2];
//	RoiEncoder re;
	{
		//Improved file selector
		try {
			UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
		} catch (Exception e) {
		}
		if (selectedTaskVariant.equals(taskVariant[1])) {
			OpenFilesDialog od = new OpenFilesDialog();
			od.setLocation(0, 0);
			od.setVisible(true);

			// Waiting for od to be done
			while (od.done == false) {
				try {
					Thread.sleep(100);
				} catch (Exception e) {
				}
			}

			if(od.filesToOpen.isEmpty()){
				// New in V0.2.1: the manager was closed, or started without a file - nothing to do
				IJ.log(PLUGIN_NAME + ": no file selected - nothing to do.");
				return;
			}
			tasks = od.filesToOpen.size();
			name = new String[tasks];
			dir = new String[tasks];
			for (int task = 0; task < tasks; task++) {
				name[task] = od.filesToOpen.get(task).getName();
				dir[task] = od.filesToOpen.get(task).getParent() + System.getProperty("file.separator");
			}
		}else if(selectedTaskVariant.equals(taskVariant[0])){
			try {
				if(WindowManager.getIDList()==null){
					stopMessage("Plugin canceled - no image open in FIJI!");
					return;
				}
				if(WindowManager.getCurrentImage().changes) {
					stopMessage("Plugin canceled - the active image had unsaved changes!"
							+ "\nCiliaQ can only process images that are saved!"
							+ "\nSave the image and retry running CiliaQ_Preparator...");
					return;
				}
				FileInfo info = WindowManager.getCurrentImage().getOriginalFileInfo();
				if(info == null || info.directory == null || info.directory.isEmpty()){	// New in V0.2.1, e.g. created or duplicated in Fiji
					stopMessage("Plugin canceled - the active image is not saved as a file (e.g. it was created or duplicated in Fiji)!"
							+ "\nSave the image and retry running CiliaQ_Preparator...");
					return;
				}
				name [0] = info.fileName;	//get name
				dir [0] = info.directory;	//get directory
				tasks = 1;
			}catch(Exception e) {
				stopMessage("Unclear error when loading the active image!"
						+ "\nTry to restart FIJI, open the image again, and run CiliaQ_Preparator again!"
						+ "\nDetailed debugging information printed to LOG window.");

				IJ.log("Detailed debugging information:"
						+ "\nError message: " + e.getMessage()
						+ "\nError localized message: " + e.getLocalizedMessage()
						+ "\nError cause: " + e.getCause() 
						+ "\nDetailed message:"
						+ "\n" + stackTraceToString(e));
				
				return;
			}			
		}else if(selectedTaskVariant.equals(taskVariant[2])){	// all open images
			try {
				if(WindowManager.getIDList()==null){
					stopMessage("Plugin canceled - no image open in FIJI!");
					return;
				}
				int IDlist [] = WindowManager.getIDList();
				tasks = IDlist.length;	
				if(tasks == 1){
					selectedTaskVariant=taskVariant[0];
					if(WindowManager.getCurrentImage().changes) {
						stopMessage("Plugin canceled - the active image had unsaved changes!"
								+ "\nCiliaQ can only process images that are saved!"
								+ "\nSave the image and retry running CiliaQ_Preparator...");
						return;
					}
					FileInfo info = WindowManager.getCurrentImage().getOriginalFileInfo();
					if(info == null || info.directory == null || info.directory.isEmpty()){	// New in V0.2.1, e.g. created or duplicated in Fiji
						stopMessage("Plugin canceled - the active image is not saved as a file (e.g. it was created or duplicated in Fiji)!"
								+ "\nSave the image and retry running CiliaQ_Preparator...");
						return;
					}
					name [0] = info.fileName;	//get name
					dir [0] = info.directory;	//get directory
				}else{
					name = new String [tasks];
					dir = new String [tasks];
					allImps = new ImagePlus [tasks];
					for(int i = 0; i < tasks; i++){
						allImps[i] = WindowManager.getImage(IDlist[i]);
						if(allImps[i].changes) {
							stopMessage("Plugin canceled - one active image had unsaved changes!"
									+ "\nCiliaQ can only process images that are saved!"
									+ "\nSave the image and retry running CiliaQ_Preparator..."
									+ "\n\nTitle of the unsaved image: " + allImps[i].getTitle());
							return;
						}
						FileInfo info = allImps[i].getOriginalFileInfo();
						if(info == null || info.directory == null || info.directory.isEmpty()){	// New in V0.2.1, e.g. created or duplicated in Fiji
							stopMessage("Plugin canceled - one open image is not saved as a file (e.g. it was created or duplicated in Fiji)!"
									+ "\nSave the image and retry running CiliaQ_Preparator..." + "\n\nTitle of the image: " + allImps[i].getTitle());
							return;
						}
						name [i] = info.fileName;	//get name
						dir [i] = info.directory;	//get directory
					}		
				}
			}catch(Exception e) {
				stopMessage("Unclear error when loading the active images!"
						+ "\nTry to restart FIJI, open the images again, and run CiliaQ_Preparator again!"
						+ "\nDetailed debugging information printed to LOG window.");
				
				IJ.log("Detailed debugging information:"
						+ "\nError message: " + e.getMessage()
						+ "\nError localized message: " + e.getLocalizedMessage()
						+ "\nError cause: " + e.getCause() 
						+ "\nDetailed message:"
						+ "\n" + stackTraceToString(e));
				
				return;
			}					
		}
	}
	
	//For BioFormats - screen for series and add tasks accordingly
	ImporterOptions bfOptions;
	int series [] = new int [tasks];
	int totSeries [] = new int [tasks];
	Arrays.fill(series, 0);
	Arrays.fill(totSeries, 1);

//	String filesList = "Files to process:\n";
	if(selectedTaskVariant.equals(taskVariant[1])){
		for(int i = tasks-1; i >= 0; i--){
			IJ.showProgress((double)(tasks-i)/tasks);
			try {
				bfOptions = new ImporterOptions();
				bfOptions.setId(""+dir[i]+name[i]+"");
				bfOptions.setVirtual(true);
				bfOptions.setOpenAllSeries(true);
				ImagePlus[] imps = BF.openImagePlus(bfOptions);
				if(imps.length > 1) {
					String [] nameTemp = new String [name.length+imps.length-1], 
							dirTemp = new String [name.length+imps.length-1];
					int [] seriesTemp = new int [nameTemp.length],
							totSeriesTemp = new int [nameTemp.length]; 
					for(int j = 0; j < i; j++) {
						nameTemp [j] = name [j]; 
						dirTemp [j] = dir [j];
						seriesTemp [j] = series [j];
						totSeriesTemp [j] = totSeries [j];
						
					}
					for(int j = 0; j < imps.length; j++) {
						nameTemp [i+j] = name [i]; 
						dirTemp [i+j] = dir [i];
						seriesTemp [i+j] = j;
						totSeriesTemp [i+j] = imps.length;
					}
					for(int j = i+1; j < name.length; j++) {
						nameTemp [j+imps.length-1] = name [j]; 
						dirTemp [j+imps.length-1] = dir [j];
						seriesTemp [j+imps.length-1] = series [j];
						totSeriesTemp [j+imps.length-1] = totSeries [j];
					}
					
					//copy arrays

					tasks = nameTemp.length;
					name = new String [tasks];
					dir = new String [tasks];
					series = new int [tasks];
					totSeries = new int [tasks];
					
					for(int j = 0; j < nameTemp.length; j++) {
						name [j] = nameTemp [j];
						dir [j] = dirTemp [j];
						series [j] = seriesTemp [j];
						totSeries [j] = totSeriesTemp [j];
//						filesList += name[j] + "\t" + dir[j] + "\t" + series[j] + "\t" + totSeries[j] + "\n";
					}
				}
				closeReaders(imps);	// New in V0.2.1: a virtual image keeps its file open until its reader is closed
			} catch (Throwable e) {
				// New in V0.2.1: a cancelled macro or a stopped thread ends the run
				rethrowIfRunEnds(e);
				/*	New in V0.2.1: e.getCause() is null for most Bio-Formats exceptions, so the log lines here threw a
				 *	NullPointerException that ended the whole run before its first image. Now the file stays one task; if it
				 *	cannot be opened either, its task reports that and the batch goes on. */
				IJ.log(PLUGIN_NAME + ": could not check " + dir[i] + name[i] + " for several series (" + e + ") - it is processed as one image.");
			}
		}
	}else{
		/*	New in V0.2.1: the series of open images. Bio-Formats gives every series of a file the same file name, so the
		 *	outputs of several series of one file got the same name, and each overwrote the one before. Bio-Formats marks
		 *	each image with its series (from 0). The file is checked for how many series it has, so that, as in the
		 *	multi-task manager, a file of one series (or an image saved since as a tif) gets no series in its name. */
		HashMap<String, Integer> seriesInFile = new HashMap<String, Integer>();
		for(int i = 0; i < tasks; i++){
			ImagePlus open = selectedTaskVariant.equals(taskVariant[0]) ? WindowManager.getCurrentImage() : allImps[i];
			Object s = open == null ? null : open.getProperty(loci.plugins.in.ImagePlusReader.PROP_SERIES);
			if(!(s instanceof Integer))	continue;
			Integer n = seriesInFile.get(dir[i] + name[i]);
			if(n == null){
				n = countSeries(dir[i] + name[i]);
				seriesInFile.put(dir[i] + name[i], n);
			}
			if(n > 1 && (Integer) s < n){
				series [i] = (Integer) s;
				totSeries [i] = n;
			}
		}
	}
	
	
	//add progressDialog or ConsoleProgress to follow processing progress
	if (showGUIs && !GraphicsEnvironment.isHeadless()) {
		ProgressDialog dialog = new ProgressDialog(name, tasks);
		progress = dialog;
		dialog.setLocation(0, 0);
		dialog.setVisible(true);
		dialog.addWindowListener(new java.awt.event.WindowAdapter() {
			public void windowClosing(WindowEvent winEvt) {
				if (processingDone == false) {
					IJ.error("Script stopped...");
				}
				continueProcessing = false;
				return;
			}
		});
	} else {
		progress = new ConsoleProgress(name, tasks);
	}
			
	
	ImagePlus imp = null, tempImp = null, procImp = null;
	
   	boolean backgroundPref = Prefs.blackBackground;
	Prefs.blackBackground =  true;
	boolean isVirtual = false;
	String reportPath = null;	// New in V0.2.1: set once an image's .tif is saved, so a failure after that still writes its report
	boolean reportWritten = false;	// New in V0.2.1: set once its complete report is written, so a later failure leaves the report alone
	HashSet<String> outputNames = new HashSet<String>();	// New in V0.2.1: the output names of this run, each used once (lower case)
	
	if(keepAwake) {
   		try {
			robo = new Robot();
		} catch (AWTException e) {
			keepAwake = false;
			progress.notifyMessage("Robot that moves the mouse to keep the computer awake could not be hired - Stay-awake mode was disabled.",
					ProgressReporter.LOG);
		}
   	}
	
	boolean recordPref = Recorder.record;
	Recorder.record = false;
	try{for(int task = 0; task < tasks; task++){
		if(keepAwake) {
			stayAwake();
		}
		// New in V0.2.1: resets per image, for the clean-up after it
		imp = null;	tempImp = null;	procImp = null;	isVirtual = false;	reportPath = null;	reportWritten = false;
		
		// New in V0.2.1: an error of this image, kept until its clean-up is done and reported after it
		Throwable failure = null;
		
		// New in V0.2.1: try - an error in this image no longer ends the batch (see the catch after the loop)
		try{running: while(continueProcessing){
			Date startDate = new Date();
			progress.updateBarText("in progress...");
			//Check for problems
			if(name[task].contains(".") && name[task].substring(name[task].lastIndexOf("."),name[task].length()).equals(".txt")){
				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": A file is no image! Could not be processed!", ProgressReporter.ERROR);
				break running;
			}
			if(name[task].contains(".") && name[task].substring(name[task].lastIndexOf("."),name[task].length()).equals(".zip")){	
				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": A file is no image! Could not be processed!", ProgressReporter.ERROR);
				break running;
			}
			//Check for problems

			if(keepAwake) {
				stayAwake();
			}
			
			//open Image
		   	try{
		   		if(selectedTaskVariant.equals(taskVariant[1])){
		   			if(name[task].contains(".tif") && totSeries [task] == 1){
		   				/* New in V0.2.1 don't allow openImage in case this tif has several series.
		   				 * Bio-Formats below opens this task's series;
		   				 * IJ.openImage always read the first only
		   				 * */
		   				imp = IJ.openImage(""+dir[task]+name[task]+"");		
		   			}else{
		   				//bio format reader
		   				bfOptions = new ImporterOptions();
		   				bfOptions.setId(""+dir[task]+name[task]+"");
		   				bfOptions.setVirtual(false);
		   				bfOptions.setAutoscale(true);
		   				bfOptions.setColorMode(ImporterOptions.COLOR_MODE_COMPOSITE);
		   				for(int i = 0; i < totSeries[task]; i++) {
		   					if(i==series[task]) {
		   						bfOptions.setSeriesOn(i, true);
		   					}else {
		   						bfOptions.setSeriesOn(i, false);
		   					}
		   				}
		   				ImagePlus [] imps = BF.openImagePlus(bfOptions);
//			   				IJ.run("Bio-Formats", "open=[" +dir[task] + name[task]
//			   						+ "] autoscale color_mode=Default rois_import=[ROI manager] view=Hyperstack stack_order=XYCZT");
		   				imp = imps [0];	
		   				imp.setDisplayMode(IJ.COMPOSITE);
		   			}
		   			imp.hide();
					imp.deleteRoi();
//			   			imp = IJ.openImage(""+dir[task]+name[task]+"");			   			
//						imp.deleteRoi();
		   		}else if(selectedTaskVariant.equals(taskVariant[0])){
		   			imp = WindowManager.getCurrentImage();
		   			imp.deleteRoi();
		   		}else{
		   			imp = allImps[task];
		   			imp.deleteRoi();
		   		}
		   	}catch (Exception e) {
		   		progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": file is no image - could not be processed!", ProgressReporter.ERROR);
				break running;
			}
		   	//open Image
		   	
		   	if(keepAwake) {
				stayAwake();
			}
		   	
		   	//Checking image
		   	if(imp.getBitDepth() == 24) {
	   			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": file is an RGB - RGB images cannot be processed! Convert to multi-channel stack for processing!", ProgressReporter.ERROR);
				break running;
	   		}
	   		
		   	//Checking image for being a virtual stack
		   	isVirtual = false;
	   		if(imp.getStack().isVirtual()) {
	   			imp = imp.duplicate();
	   			// Only once imp is the copy: the clean-up after the image closes imp when this is set, and must never close the user's own stack
	   			isVirtual = true;
	   			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": Image " + name [task] + " was a virtual stack image. Copied into work space for processing!", ProgressReporter.LOG);
	   		}
	   		
	   		//Checks that require the open image (Introduced in V0.2.0)
		   	if(!validateAgainstImage(imp, task)){
		   		break running;
		   	}
		   	
		   	//Create Outputfilename
		   	progress.updateBarText("Create output filename");				
			String filePrefix;
			if(name[task].contains(".")){
				filePrefix = name[task].substring(0,name[task].lastIndexOf("."));
			}else{
				filePrefix = name[task];
			}
			if(totSeries [task] > 1) {
				filePrefix += "_s" + (series[task] + 1);
			}
			filePrefix = dir[task] + filePrefix;
			
			String nameEnd = "_CQP";
			
			if(chosenOutputName.equals(outputVariant[1])){
				//saveDate
				nameEnd += "_" + NameDateFormatter.format(startDate);
			}
			
			/*	New in V0.2.1: each output name once per run. Two images of one run could get the same name (e.g. cell.tif
			 *	and cell.czi in one folder), and the later one overwrote the outputs of the earlier one without a word.
			 *	Compared in lower case, as Windows and macOS do with file names. */
			String outputName = filePrefix + nameEnd;
			for(int k = 2; !outputNames.add(outputName.toLowerCase(Locale.ROOT)); k++){
				outputName = filePrefix + "_" + k + nameEnd;
			}
			if(!outputName.equals(filePrefix + nameEnd)){
				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": an earlier image of this run has the same output name ("
						+ new File(filePrefix + nameEnd).getName() + "), so this one is saved as " + new File(outputName).getName()
						+ " (.tif and .txt)", ProgressReporter.NOTIFICATION);
			}
			filePrefix = outputName;
		   	
			if(keepAwake) {
				stayAwake();
			}
			
		/******************************************************************
		*** 						Processing							***	
		*******************************************************************/
		   	double threshold, thresholdsHyst [][];
		   	procImp = imp.duplicate();
		   	procImp.setCalibration(imp.getCalibration());
		   	procImp.deleteRoi();
		   	procImp.hide();
		   	
			//start logging metadata
			// V0.2.0: a plain text collector rather than ij.text.TextPanel, whose AWT
			// Scrollbars cannot be constructed under --headless.
			TextCollector tp1 = new TextCollector("results");
			addSettingsBlockToPanel(tp1,  startDate, name[task], totSeries[task]>1, series[task]);
			
			/*	V0.2.1: Report any unrecognised macro values
			 *	(the Log, as macro runs use ConsoleProgress, and the CQP.txt report's "Notes and errors").
			 * */
			if(macroWarnings != null && !macroWarnings.isEmpty()){
				for(int w = 0; w < macroWarnings.size(); w++){
					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": macro settings: "
							+ macroWarnings.get(w), ProgressReporter.NOTIFICATION);
				}
			}
			
			// V0.2.1: settings of an earlier version (warnOlderVersion), noted in every image's report
			if(olderVersionNote != null){
				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": " + olderVersionNote, ProgressReporter.NOTIFICATION);
			}
			
			tp1.append("");
			
			/*	New V0.2.1: per-image counters*/
			if(maskVoxelCount != null) {
				Arrays.fill(maskVoxelCount, 0L);
			}
			if(zeroIntensityVoxelCount != null) {
				Arrays.fill(zeroIntensityVoxelCount, 0L);
			}
			if(infiniteVoxelCount != null) {
				Arrays.fill(infiniteVoxelCount, 0L);
			}
			currentChannelIndex = -1;
			lastFallbackNote = null;
			
			if(pendingRidgeLabels != null) {
				Arrays.fill(pendingRidgeLabels, null);
			}
			if(pendingExpansionLabels != null) {
				Arrays.fill(pendingExpansionLabels, null);
			}
			
			//processing
			int addC = 0;
			
			// The channels not segmented because they hold no signal (isFlat): reportMaskMetrics gives them no threshold note
			boolean [] notSegmented = new boolean [channelIDs.length];
			
		   	for(int c = 0; c < channelIDs.length; c++){
		   		if(keepAwake) {
					stayAwake();
				}
		   		{
		   			if(includeDuplicateChannel [c]){
		   				addC ++;
		   			}
		   			
		   			tempImp = copyChannel(procImp, channelIDs[c], false, false);
		   			
		   			currentChannelIndex = c; // so segmentImage knows where to count
		   			if(medianFilter [c]){	// New in V0.2.1
		   				// A median filter suppresses salt-and-pepper noise while preserving edges, which a Gaussian cannot;
		   				progress.updateBarText("Median filter for channel " + channelIDs [c] + " ...");
		   				applyMedianFilter(tempImp, medianRadius [c]);
		   			}
		   			
		   			if(preBlur [c]){
		   				progress.updateBarText("Pre-segmentation blur for channel " + channelIDs [c] + " ...");
		   				tempImp = blurGaussian(tempImp, preBlurRadius [c]);
		   			}
		   			
		   			if(subtractBackground [c]){
		   				progress.updateBarText("Subtract background for channel " + channelIDs [c] + " ...");		
			   			if(tempImp.getStackSize()>1){
				   			IJ.run(tempImp, "Subtract Background...", "rolling=" + subtractBGRadius [c] + " stack");
				   		}else{
				   			IJ.run(tempImp, "Subtract Background...", "rolling=" + subtractBGRadius [c]);
				   		}
			   		}
		   			
		   			if(keepAwake) {
						stayAwake();
					}
		   			
		   			if(divideBackground [c]){
		   				progress.updateBarText("Divide by background for channel " + channelIDs [c] + " ...");	
			   			tempImp = divideByBackground(tempImp, divideBGRadius [c]);
			   		}
		   			
		   			if(keepAwake) {
						stayAwake();
					}
		   			
		   			if(additionalBlur [c]) {
		   				progress.updateBarText("Blur " + channelIDs [c] + " ...");
		   				tempImp = blurGaussian(tempImp, additionalBlurRadius [c]);
		   			}
		   			
		   			// New in V0.2.1: Optional use of a 16-bit and not 8-bit histogram
		   			if(histogram16bit [c] && (tempImp.getBitDepth() != 16 || !usesAutoThresholds(chosenAlgorithms [c]))){
		   				String h16 = "the full 16-bit histogram is selected, but " + (tempImp.getBitDepth() != 16
		   						? "the channel is " + tempImp.getBitDepth() + "-bit after preprocessing, so the usual histogram is used"
		   						: chosenAlgorithms [c] + " computes no automatic threshold from a histogram, so it has no effect");
		   				progress.notifyMessage("Channel " + channelIDs [c] + ": " + h16, ProgressReporter.NOTIFICATION);
		   				tp1.append("	NOTE	Channel " + channelIDs [c] + ": " + h16);
		   			}
		   			
		   			if(keepAwake) {
						stayAwake();
					}
		   			
					/*
					 * New in V0.2.1: a channel without signal (every voxel the same value after
					 * preprocessing, see isFlat) is not segmented: its segmented channel is empty,
					 * the image is saved and the batch goes on. An automatic threshold would flood
					 * the binary output, and ridge detection and its seeds would refuse the whole
					 * image.
					 */
					if (isFlat(tempImp, 0, 0)) {
						progress.notifyMessage("Task " + (task + 1) + "/" + tasks + ", channel " + channelIDs[c]
								+ ": every voxel has the same value after preprocessing (no signal) - the channel was not segmented,"
								+ " its segmented channel is empty.", ProgressReporter.NOTIFICATION);
						// the header of the method's own path (importSettings stops at it); CANNY 3D writes "Threshold(s)" too
						tp1.append((RIDGE_DETECTION.equals(chosenAlgorithms[c]) ? "Ridge detection"
								: SPOT_DETECTION.equals(chosenAlgorithms[c]) ? "Spot detection"
										: EXPANSION_SEEDS.equals(chosenAlgorithms[c]) ? "Expansion from seeds"
												: "HYSTERESIS threshold".equals(chosenAlgorithms[c]) ? "Hysteresis threshold(s)"
														: "Threshold(s)")
								+ " for channel " + channelIDs[c]);
						tp1.append("	Not segmented	every voxel has the same value after preprocessing (no signal)");
						notSegmented [c] = true;
						clearChannel(procImp, channelIDs[c], 0);
						tempImp.changes = false;
						tempImp.close();
						continue;
					}
		   			
		   			if(chosenAlgorithms [c].equals("CANNY 3D")){
		   				progress.updateBarText("Segment channel " + channelIDs [c] + " with CANNY 3D ...");
		   				tp1.append("Threshold(s) for channel " + channelIDs [c]);
		   				if(CiliaQPrepStatistics.countNonFinite(tempImp) > 0){
		   					// New in V0.2.1: see nonFiniteMessage
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": "
		   							+ nonFiniteMessage(tempImp, "Canny 3D cannot compute its edges with them, so the segmented channel would be empty")
		   							+ "\nThis image was not processed - no output was written.", ProgressReporter.ERROR);
		   					break running;
		   				}
		   				
		   				String cannyMemory = cannyPools(tempImp, cannySettings [c], separateTimesteps [c]) ? cannyMemoryProblem(tempImp) : null;
		   				if(cannyMemory != null){
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": " + cannyMemory
		   							+ "\nThis image was not processed - no output was written.", ProgressReporter.ERROR);
		   					break running;
		   				}
		   				
		   				try {
		   					segmentUsingCanny3D(tempImp, progress, cannySettings [c], procImp, channelIDs [c], separateTimesteps [c], tp1); 				   				
			   			}catch(Exception e) {
			   				rethrowIfRunEnds(e);	// a cancelled macro ends the run, as in the catch after the task loop
			   				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
			   						+ ": Applying Canny 3D failed. This image was not processed - no output was written."
			   						+ "\nVerify that you have the 3D ImageJ Suite installed - for more information see"
			   						+ "\nhttps://github.com/hansenjn/CiliaQ/wiki/Installing-CiliaQ"
			   						+ "\nIf you had the 3D ImageJ Suite installed, please report the following information as an issue on the CiliaQ github page or contact developer with the error information:"
									+ "\nError message: " + e.getMessage()
									+ "\nError localized message: " + e.getLocalizedMessage()
									+ "\nError cause: " + e.getCause() 
									+ "\nDetailed message:"
									+ "\n" + stackTraceToString(e), ProgressReporter.ERROR);
							break running;
			   			}		   				
			   			tempImp.changes = false;
			   			tempImp.close();
		   			}else if(chosenAlgorithms [c].equals("HYSTERESIS threshold")){
		   				progress.updateBarText("Segment channel " + channelIDs [c] + " with HYSTERESIS threshold ...");
		   				tp1.append("Hysteresis threshold(s) for channel " + channelIDs [c]);
		   				thresholdsHyst = getHysteresisThresholds(tempImp, c, separateTimesteps [c], progress);
		   				
		   				// New in V0.2.1: a time step without signal gets no threshold (+Infinity), see flatParts and segmentUsingHysteresis.
		   				// With both thresholds custom, every time step has its own row anyway, so this holds pooled too (as CUSTOM threshold).
		   				if(separateTimesteps [c] || (chosenLowAlg [c].equals(hystAlgorithms [0]) && chosenHighAlg [c].equals(hystAlgorithms [0]))){
		   					boolean [][] flatHyst = flatParts(tempImp, thresholdsHyst.length, 1, channelIDs [c], task, progress);
		   					for(int t = 0; t < thresholdsHyst.length; t++) {
		   						if(flatHyst [t][0]) {
		   							thresholdsHyst [t] = new double [] {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
		   						}
		   					}
		   				}
		   				
			   			tp1.append("	Time step #	Low Threshold	High Threshold");
			   			for(int t = 0; t < procImp.getNFrames(); t++){
		   					tp1.append("	" + df0.format(t+1) + "	" + df3.format(thresholdsHyst[t][0]) + "	" + df3.format(thresholdsHyst[t][1]));				
			   			}
			   			warnOnHysteresisThresholdOrder(thresholdsHyst, channelIDs [c], task);   // New warning in V0.2.0
			   			
			   			try {
				   			segmentUsingHysteresis(tempImp, progress, thresholdsHyst, procImp, channelIDs [c]);			   				
			   			}catch(Exception e) {
			   				rethrowIfRunEnds(e);	// a cancelled macro ends the run, as in the catch after the task loop
			   				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
			   						+ ": Hysteresis Thresholding failed. This image was not processed - no output was written."
			   						+ "\nVerify that you have the 3D ImageJ Suite installed - for more information see"
			   						+ "\nhttps://github.com/hansenjn/CiliaQ/wiki/Installing-CiliaQ"
			   						+ "\nIf you had the 3D ImageJ Suite installed, please report the following information as an issue on the CiliaQ github page or contact developer with the error information:"
									+ "\nError message: " + e.getMessage()
									+ "\nError localized message: " + e.getLocalizedMessage()
									+ "\nError cause: " + e.getCause() 
									+ "\nDetailed message:"
									+ "\n" + stackTraceToString(e), ProgressReporter.ERROR);
							break running;
			   			}
			   			tempImp.changes = false;
			   			tempImp.close();
		   			}else if(chosenAlgorithms [c].equals(SPOT_DETECTION)){
		   				progress.updateBarText("Segment channel " + channelIDs [c] + " with SPOT DETECTION ...");
		   				try {
		   					segmentUsingSpotDetection(tempImp, progress, spotSettings [c],
		   							procImp, channelIDs [c], separateTimesteps [c], tp1);
		   				}catch(SettingsRejectedException e) {
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": "
		   							+ e.getMessage() + "\nThis image was not processed - no output was written.",
		   							ProgressReporter.ERROR);
		   					break running;
		   				}catch(Exception e) {
		   					rethrowIfRunEnds(e);	// a cancelled macro ends the run, as in the catch after the task loop
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
		   							+ ": Spot detection failed. This image was not processed - no output was written."
		   							+ "\nError message: " + e.getMessage()
									+ "\nError localized message: " + e.getLocalizedMessage()
									+ "\nError cause: " + e.getCause() 
									+ "\nDetailed message:"
									+ "\n" + stackTraceToString(e), ProgressReporter.ERROR);
		   					break running;
		   				}
		   				tempImp.changes = false;
		   				tempImp.close();
		   			}else if(chosenAlgorithms [c].equals(EXPANSION_SEEDS)){
		   				progress.updateBarText("Segment channel " + channelIDs [c] + " with EXPANSION from seeds ...");
		   				try {
		   					procImp = segmentUsingExpansion(tempImp, progress, expansionSettings [c],
		   							procImp, channelIDs [c], c, c, task, tp1);
		   				}catch(SettingsRejectedException e) {
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": "
		   							+ e.getMessage() + "\nThis image was not processed - no output was written.",
		   							ProgressReporter.ERROR);
		   					break running;
		   				}catch(Exception e) {
		   					rethrowIfRunEnds(e);	// a cancelled macro ends the run, as in the catch after the task loop
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
		   							+ ": Expansion from seeds failed. This image was not processed - no output was written."
		   							+ "\nError message: " + e.getMessage()
									+ "\nError localized message: " + e.getLocalizedMessage()
									+ "\nError cause: " + e.getCause() 
									+ "\nDetailed message:"
									+ "\n" + stackTraceToString(e), ProgressReporter.ERROR);
		   					break running;
		   				}
		   				tempImp.changes = false;
		   				tempImp.close();
		   			}else if(chosenAlgorithms [c].equals(RIDGE_DETECTION)){
		   				progress.updateBarText("Segment channel " + channelIDs [c] + " with RIDGE DETECTION ...");
		   				try {
		   					procImp = segmentUsingRidgeDetection(tempImp, progress, ridgeSettings [c],
		   							procImp, channelIDs [c], c, tp1);
		   				}catch(SettingsRejectedException e) {
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": "
		   							+ e.getMessage() + "\nThis image was not processed - no output was written.",
		   							ProgressReporter.ERROR);
		   					break running;
		   				}catch(Exception e) {
		   					rethrowIfRunEnds(e);	// a cancelled macro ends the run, as in the catch after the task loop
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
		   							+ ": Ridge detection failed. This image was not processed - no output was written."
		   							+ "\nError message: " + e.getMessage()
									+ "\nError localized message: " + e.getLocalizedMessage()
									+ "\nError cause: " + e.getCause() 
									+ "\nDetailed message:"
									+ "\n" + stackTraceToString(e), ProgressReporter.ERROR);
		   					break running;
		   				}
		   				tempImp.changes = false;
		   				tempImp.close();
		   			}else if(ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(
		   					chosenAlgorithms [c])){
		   				/*
		   				 * A local threshold surface is inherently PER SLICE - the local mean and sd
		   				 * are 2D - so this branch ignores the stack-processing choice.
		   				 */
		   				progress.updateBarText("Phansalkar local threshold for channel "
		   						+ channelIDs [c] + " ...");
		   				tp1.append("Threshold(s) for channel " + channelIDs [c]);
		   				if(CiliaQPrepStatistics.countNonFinite(tempImp) > 0){
		   					// New in V0.2.1: see nonFiniteMessage
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": "
		   							+ nonFiniteMessage(tempImp, "PHANSALKAR normalises by the minimum and maximum of the stack, so its threshold would not be a number")
		   							+ "\nThis image was not processed - no output was written.", ProgressReporter.ERROR);
		   					break running;
		   				}
		   				if(phansalkarSettings [c] == null)
		   					phansalkarSettings [c] = ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.initDefault();
		   				ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings ps = phansalkarSettings [c];
		   				String pwarn = ps.rangeWarning();
		   				if(pwarn != null){
		   					progress.notifyMessage("Channel " + channelIDs [c] + ": " + pwarn,
		   							ProgressReporter.NOTIFICATION);
		   				}
		   				
		   				/*
		   				 * Normalise by the STACK maximum, not the type maximum and not the slice
		   				 * maximum. exp(-q*mean) acts on a [0,1]-normalised image so the divisor changes
		   				 * the result; dividing 16-bit data by 65535 would compress these images into
		   				 * [0, 0.5]. Using the stack maximum rather than each slice's keeps the surfaces
		   				 * of different slices on one scale.
		   				 * 
		   				 * With "Threshold every time step independently", each time step is normalised by its own range, so a time
		   				 * step that is brighter as a whole (e.g. before bleaching) keeps the sensitivity of the others. */
		   				boolean pPerFrame = separateTimesteps [c] && procImp.getNFrames() > 1;
		   				double [][] pNorm = new double [pPerFrame ? procImp.getNFrames() : 1][];
		   				if(pPerFrame){
		   					tp1.append("	Normalisation range	per time step (Threshold every time step independently)");
		   					tp1.append("	Time step #	Normalisation range (min - max)");
		   					for(int t = 0; t < pNorm.length; t++){
		   						pNorm [t] = ciliaQ_Prep_jnh.local_threshold.Phansalkar.frameRange(tempImp, t+1);
		   						tp1.append("	" + df0.format(t+1) + "	" + df3.format(pNorm [t][0]) + " - " + df3.format(pNorm [t][1]));
		   					}
		   				}else{
		   					pNorm [0] = ciliaQ_Prep_jnh.local_threshold.Phansalkar.stackRange(tempImp);
		   					tp1.append("	Normalisation range (stack min - max)	" + df3.format(pNorm [0][0])
		   							+ " - " + df3.format(pNorm [0][1]));
		   				}
		   				tp1.append("	Time step #	Slice #	Threshold range");
		   				/*	A plane without signal is not segmented, as with every other threshold (flatParts): on a plane of one value
		   				 *	the local standard deviation is 0, so the threshold falls below the value and the whole plane would pass. */
		   				boolean [][] pFlat = flatParts(tempImp, procImp.getNFrames(), procImp.getNSlices(), channelIDs [c], task, progress);
		   				for(int t = 0; t < procImp.getNFrames(); t++){
		   					progress.updateBarText("Applying segmentation to channel " + channelIDs [c] + " ...");
		   					progress.addToBar(1.0/procImp.getNFrames());
		   					for(int sl = 0; sl < procImp.getNSlices(); sl++){
		   						if(keepAwake)	stayAwake();
		   						int tempIdx = tempImp.getStackIndex(1, sl+1, t+1)-1;
		   						if(pFlat [t][sl]){
		   							tp1.append("	" + df0.format(t+1) + "	" + df0.format(sl+1) + "	" + df3.format(Double.POSITIVE_INFINITY));
		   							this.segmentImage(procImp, Double.POSITIVE_INFINITY, procImp.getStackIndex(channelIDs [c], sl+1, t+1)-1,
		   									tempImp, tempIdx);
		   							continue;
		   						}
		   						float [] surf = ciliaQ_Prep_jnh.local_threshold.Phansalkar.surface(
		   								tempImp.getStack().getProcessor(tempIdx+1), ps.radius,
		   								pNorm [pPerFrame ? t : 0][0], pNorm [pPerFrame ? t : 0][1], ps.k, ps.r, ps.p, ps.q);
		   						double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
		   						for(int i = 0; i < surf.length; i++){
		   							if(surf [i] < mn)	mn = surf [i];
		   							if(surf [i] > mx)	mx = surf [i];
		   						}
		   						tp1.append("	" + df0.format(t+1) + "	" + df0.format(sl+1)
		   								+ "	" + df3.format(mn) + " - " + df3.format(mx));
		   						this.segmentImageWithSurface(procImp, surf, tempImp.getWidth(), 0.0,
		   								procImp.getStackIndex(channelIDs [c], sl+1, t+1)-1,
		   								tempImp, tempIdx,
		   								true);	// Strict, see segmentImageWithSurface
		   					}
		   				}
		   				tempImp.changes = false;
		   				tempImp.close();
		   			}else if(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(
		   					chosenAlgorithms [c])){
		   				/*
		   				 * Separate from the plain-threshold branch below because the LOCAL variant
		   				 * produces a threshold SURFACE rather than one number, so it cannot travel
		   				 * through getThresholds' double[]. The GLOBAL variant could, but keeping both
		   				 * here means the two share one code path and one report format.
		   				 */
		   				boolean localMethod = ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL
		   						.equals(chosenAlgorithms [c]);
		   				progress.updateBarText("Determine fraction-of-range threshold for channel "
		   						+ channelIDs [c] + " ...");
		   				tp1.append("Threshold(s) for channel " + channelIDs [c]);
		   				if(CiliaQPrepStatistics.countNonFinite(tempImp) > 0){
		   					// New in V0.2.1: see nonFiniteMessage
		   					progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": "
		   							+ nonFiniteMessage(tempImp, "FRACTION takes percentiles of all voxels, so its threshold would be infinite or not a number")
		   							+ "\nThis image was not processed - no output was written.", ProgressReporter.ERROR);
		   					break running;
		   				}
		   				if(fractionSettings [c] == null)
		   					fractionSettings [c] = ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.initDefault();
		   				String fwarn = fractionSettings [c].rangeWarning(localMethod);
		   				if(fwarn != null){
		   					progress.notifyMessage("Channel " + channelIDs [c] + ": " + fwarn,
		   							ProgressReporter.NOTIFICATION);
		   				}
		   				ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result [][] fres =
		   						getFractionThresholds(tempImp, fractionSettings [c], localMethod,
		   								chosenStackMethods [c], separateTimesteps [c], progress);
		   				
		   				// Parts without signal are not segmented
		   				boolean [][] fFlat = flatParts(tempImp, fres.length, fres [0].length, channelIDs [c], task, progress);
		   				boolean fPerSlice = chosenStackMethods [c].equals(STACK_PER_SLICE);
		   				
		   				if(fPerSlice)					tp1.append("	Time step #	Slice #	Threshold");
		   				else if(separateTimesteps [c])	tp1.append("	Time step #	Threshold");
		   				for(int t = 0; t < procImp.getNFrames(); t++){
		   					progress.updateBarText("Applying segmentation to channel " + channelIDs [c] + " ...");
		   					progress.addToBar(0.2/procImp.getNFrames());
		   					ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result [] row =
		   							fres [fres.length == 1 ? 0 : Math.min(t, fres.length-1)];
		   					if(!fPerSlice && separateTimesteps [c]){
		   						ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result r0 = row [0];
		   						tp1.append("	" + df0.format(t+1) + "	" + df3.format(r0.global)
		   								+ (localMethod ? "	(local " + df3.format(r0.surfaceMin) + " - "
		   										+ df3.format(r0.surfaceMax) + ")" : ""));
		   					}else if(!fPerSlice && t == 0){
		   						tp1.append("	All timesteps:	" + df3.format(row [0].global));
		   						if(localMethod)
		   							tp1.append("	Local threshold surface range:	"
		   									+ df3.format(row [0].surfaceMin) + " - "
		   									+ df3.format(row [0].surfaceMax));
		   					}
		   					for(int sl = 0; sl < procImp.getNSlices(); sl++){
		   						ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result r =
		   								row [row.length == 1 ? 0 : Math.min(sl, row.length-1)];
		   						if(fPerSlice){
		   							tp1.append("	" + df0.format(t+1) + "	" + df0.format(sl+1)
		   									+ "	" + df3.format(r.global)
		   									+ (localMethod ? "	(local " + df3.format(r.surfaceMin) + " - "
		   											+ df3.format(r.surfaceMax) + ")" : ""));
		   						}
		   						
		   						if(fFlat [fres.length == 1 ? 0 : Math.min(t, fres.length-1)][row.length == 1 ? 0 : Math.min(sl, row.length-1)]){
		   							// No signal
		   							this.segmentImage(procImp, Double.POSITIVE_INFINITY, procImp.getStackIndex(channelIDs [c], sl+1, t+1)-1,
		   									tempImp, tempImp.getStackIndex(1, sl+1, t+1)-1);
		   							continue;
		   						}
		   						
		   						this.segmentImageWithSurface(procImp, r,
		   								procImp.getStackIndex(channelIDs [c], sl+1, t+1)-1,
		   								tempImp, tempImp.getStackIndex(1, sl+1, t+1)-1);
		   					}
		   				}
		   				tempImp.changes = false;
		   				tempImp.close();
		   			}else {
		   				progress.updateBarText("Determine threshold for channel " + channelIDs [c] + " ...");				   			
			   			tp1.append("Threshold(s) for channel " + channelIDs [c]);
			   			/*	Thresholds are [time step][slice]. Every non-per-slice mode returns a single
			   			 *	slice entry, which thresholdAt broadcasts, so the per-slice option shares this
			   			 *	one apply loop instead of getting a parallel one. */
			   			double [][] thr2;
			   			boolean perSlice = chosenStackMethods [c].equals(STACK_PER_SLICE);
			   			if(!chosenAlgorithms [c].equals("CUSTOM threshold")) {
			   				thr2 = getThresholdsPerSlice(tempImp, chosenStackMethods [c], chosenAlgorithms [c], separateTimesteps [c], progress);
			   			}else {
			   				thr2 = new double [procImp.getNFrames()][1];
			   				for(int t = 0; t < thr2.length; t++)	thr2 [t][0] = customThr [c];
			   			}

						// New in V0.2.1: a part without signal gets no threshold (+Infinity, nothing segmented), see flatParts;
						boolean[][] flatThr = flatParts(tempImp, thr2.length, thr2[0].length, channelIDs[c], task,
								progress);
						for (int g = 0; g < thr2.length; g++)
							for (int s = 0; s < thr2[g].length; s++)
								if (flatThr[g][s])
									thr2[g][s] = Double.POSITIVE_INFINITY;

			   			threshold = thr2 [0][0];
			   			if(perSlice && !chosenAlgorithms [c].equals("CUSTOM threshold")){
			   				tp1.append("	Time step #	Slice #	Threshold");
			   			}else if(chosenAlgorithms [c].equals("CUSTOM threshold") || !separateTimesteps [c]){
			   				tp1.append("	All timesteps:	" + df3.format(chosenAlgorithms [c].equals("CUSTOM threshold") ? customThr [c] : threshold));
			   			}else{
			   				tp1.append("	Time step #	Threshold");
			   			}
			   			for(int t = 0; t < procImp.getNFrames(); t++){
			   				progress.updateBarText("Applying segmentation to channel " + channelIDs [c] + " ...");
			   				progress.addToBar(0.2/procImp.getNFrames());
			   				if(!perSlice && separateTimesteps [c] && !chosenAlgorithms [c].equals("CUSTOM threshold")){
			   					threshold = thresholdAt(thr2, t, 0);
			   					tp1.append("	" + df0.format(t+1) + "	" + df3.format(threshold));
			   				}
			   				for(int s = 0; s < procImp.getNSlices(); s++){
			   					double thrHere = thresholdAt(thr2, t, s);
			   					if(perSlice && !chosenAlgorithms [c].equals("CUSTOM threshold")){
			   						tp1.append("	" + df0.format(t+1) + "	" + df0.format(s+1)
			   								+ "	" + df3.format(thrHere));
			   					}
					   			this.segmentImage(procImp, thrHere, procImp.getStackIndex(channelIDs [c], s+1, t+1)-1, 
					   					tempImp, tempImp.getStackIndex(1, s+1, t+1)-1);		   					
			   				}
			   			}
			   			tempImp.changes = false;
			   			tempImp.close();
		   			}
		   		}
		   	}
		   	
		   	/*
		   	 * One promotion for all ridge channels, then write every stashed label set. Deferred to
		   	 * here so a promotion cannot disturb another channel's segmentation or display state.
		   	 */
		   	currentChannelIndex = -1;	// New in V0.2.1: after the channel loop, no channel's switches apply
		   	procImp = finishPendingLabels(procImp, progress, tp1);

			if(pendingRidgeLabels != null) {
				Arrays.fill(pendingRidgeLabels, null);
			}
			if(pendingExpansionLabels != null) {
				Arrays.fill(pendingExpansionLabels, null);
			}

		   	/*
			 * Mask metrics and the "the threshold removed nothing" check. AFTER
		   	 * finishPendingLabels, because the label-producing methods have written nothing before it and
		   	 * would all measure as empty.
		   	 */
		   	reportMaskMetrics(procImp, imp, tp1, progress, task, tasks, notSegmented);

		   	if(addC > 0){
		   		tempImp = IJ.createHyperStack(imp.getTitle() + " cq", imp.getWidth(), imp.getHeight(), 
		   				imp.getNChannels()+addC,
		   				imp.getNSlices(), imp.getNFrames(), procImp.getBitDepth());
		   		tempImp.setCalibration(imp.getCalibration());
		   		tempImp.setProperty("Info", imp.getProperty("Info"));	// Added V0.2.1: the input's metadata (Image > Show Info)
		   		tempImp.setDisplayMode(IJ.COMPOSITE);
		   		
		   		int indexOld, indexNew;
		   		int cNew = 0;
		   		for(int s = 0; s < procImp.getNSlices(); s++){
		   			for(int f = 0; f < procImp.getNFrames(); f++){
		   				cNew = 0;
		   				for(int c = 0; c < procImp.getNChannels(); c++){
		   					indexOld = procImp.getStackIndex(c+1, s+1, f+1)-1;
		   					indexNew = tempImp.getStackIndex(c+cNew+1, s+1, f+1)-1;
		   					copyPlane(procImp.getStack(), indexOld, tempImp.getStack(), indexNew);
		   					for(int i = 0; i < channelIDs.length; i++){
		   						if(c+1 == channelIDs [i] && includeDuplicateChannel [i]){
		   							cNew ++;
		   							indexOld = imp.getStackIndex(c+1, s+1, f+1)-1;
		   							indexNew = tempImp.getStackIndex(c+cNew+1, s+1, f+1)-1;
		   							copyPlane(imp.getStack(), indexOld, tempImp.getStack(), indexNew);
		   						}
		   					}
		   				}
		   			}
		   		}
		   		
		   		LUT [] originalLuts = new LUT [imp.getNChannels()];
			   	for(int c = 0; c < imp.getNChannels(); c++){
			   		imp.setC(c+1);
			   		originalLuts[c] = imp.getChannelProcessor().getLut();
			   	}
			   	
			   	/*
			   	 * Capture the LUT each procImp channel carries AFTER finishPendingLabels: label-producing
			   	 * channels (ridge, expansion) now hold a Glasbey LUT, which must survive the reassembly
			   	 * below - otherwise setLuts overwrites it with the original (e.g. blue) source LUT and the
			   	 * labels become unreadable. isLabelChannel marks which channels those are.
			   	 */
			   	LUT [] procLuts = new LUT [procImp.getNChannels()];
			   	boolean [] isLabelChannel = new boolean [procImp.getNChannels()];
			   	for(int c = 0; c < procImp.getNChannels(); c++){
			   		if(procImp.isComposite()){
			   			procLuts [c] = ((CompositeImage) procImp).getChannelLut(c+1);
			   		}else{
			   			procImp.setC(c+1);
			   			procLuts [c] = procImp.getChannelProcessor().getLut();
			   		}
			   		for(int k = 0; k < channelIDs.length; k++){
			   			if(channelIDs [k] == c+1 && (RIDGE_DETECTION.equals(chosenAlgorithms [k])
			   					|| EXPANSION_SEEDS.equals(chosenAlgorithms [k]))){
			   				isLabelChannel [c] = true;
			   				break;
			   			}
			   		}
			   	}
			   	
			   	LUT [] newLuts = new LUT [tempImp.getNChannels()];
			   	
			   	// 1-based ci channel where each procImp channel lands, recorded as we build so the display
			   	// range can be re-applied to label channels without re-deriving the offset (which drifts).
			   	int [] ciChannelForProcChannel = new int [procImp.getNChannels()];
			   	
			   	tp1.append("Channels in output image:");
			   	cNew = 0;
			   	String copyStr;
			   	boolean search;
		   		for(int c = 0; c < procImp.getNChannels(); c++){
		   			if(keepAwake) {
						stayAwake();
					}
		   			// Label channels keep their Glasbey LUT (from procImp); others keep the source LUT.
		   			newLuts [c+cNew] = isLabelChannel [c] ? procLuts [c] : originalLuts [c];
		   			ciChannelForProcChannel [c] = c + cNew + 1;	// 1-based position of this channel in ci
		   			search = false;
					for(int i = 0; i < channelIDs.length; i++){
						if(c+1 == channelIDs [i]){
   							search = true;
   							break;
						}
					}
					if(search){
						tp1.append("Channel " + (c+1+cNew) + ":	" + "previous channel " + (c+1) + " (segmented)");
						for(int s = 0; s < procImp.getNSlices(); s++){
		   					for(int f = 0; f < procImp.getNFrames(); f++){
		   						indexOld = imp.getStackIndex(c+1, s+1, f+1)-1;
			   					indexNew = tempImp.getStackIndex(c+cNew+1, s+1, f+1)-1;
			   					try{
			   						String label = imp.getStack().getSliceLabel(indexOld+1);
			   						if(label == null || label.isEmpty()){
				   						copyStr = "Channel " + (c+1) + " S" + (s+1) + "/" + procImp.getNSlices() 
				   							+  " T" + (f+1) + "/" + procImp.getNFrames();
				   					}else{
				   						copyStr = label;
				   					}
			   					}catch(Exception e){
			   						copyStr = "Channel " + (c+1) + " S" + (s+1) + "/" + procImp.getNSlices() 
		   							+  " T" + (f+1) + "/" + procImp.getNFrames();
			   					}				   					
			   					tempImp.getStack().setSliceLabel((isLabelChannel [c] ? SEGM_LABELS_MARK : SEGM_MARK) + copyStr, indexNew+1);	// New in V0.2.1: label channels marked as such (CiliaQ's label mode)
		   					}
						}
						
						for(int i = 0; i < channelIDs.length; i++){
							if(c+1 == channelIDs [i] && includeDuplicateChannel [i]){
								cNew ++;
   								newLuts [c+cNew] = originalLuts [c];
   								tp1.append("Channel " + (c+1+cNew) + ":	" + "previous channel " + (c+1) + "");
   								
   								for(int s = 0; s < procImp.getNSlices(); s++){
   				   					for(int f = 0; f < procImp.getNFrames(); f++){
	   				   					indexOld = imp.getStackIndex(c+1, s+1, f+1)-1;
					   					indexNew = tempImp.getStackIndex(c+cNew+1, s+1, f+1)-1;
					   					try{
					   						String label = imp.getStack().getSliceLabel(indexOld+1);
					   						if(label == null || label.isEmpty()){
						   						copyStr = "Channel " + (c+1) + " S" + (s+1) + "/" + procImp.getNSlices() 
					   							+  " T" + (f+1) + "/" + procImp.getNFrames();
						   					}else{
						   						copyStr = label;
						   					}
					   					}catch(Exception e){
					   						copyStr = "Channel " + (c+1) + " S" + (s+1) + "/" + procImp.getNSlices() 
				   							+  " T" + (f+1) + "/" + procImp.getNFrames();
					   					}					   					
					   					tempImp.getStack().setSliceLabel(copyStr, indexNew+1);
   				   					}
   								}   								
							}
						}
					}else{
						tp1.append("Channel " + (c+1+cNew) + ":	" + "previous channel " + (c+1) + "");
						for(int s = 0; s < procImp.getNSlices(); s++){
		   					for(int f = 0; f < procImp.getNFrames(); f++){
		   						indexOld = imp.getStackIndex(c+1, s+1, f+1)-1;
			   					indexNew = tempImp.getStackIndex(c+cNew+1, s+1, f+1)-1;
			   					try{
			   						String label = imp.getStack().getSliceLabel(indexOld+1);
			   						if(label == null || label.isEmpty()){
				   						copyStr = "Channel " + (c+1) + " S" + (s+1) + "/" + procImp.getNSlices() 
			   							+  " T" + (f+1) + "/" + procImp.getNFrames();
				   					}else{
				   						copyStr = label;
				   					}
			   					}catch(Exception e){
			   						copyStr = "Channel " + (c+1) + " S" + (s+1) + "/" + procImp.getNSlices() 
		   							+  " T" + (f+1) + "/" + procImp.getNFrames();
			   					}			   					
			   					tempImp.getStack().setSliceLabel(copyStr, indexNew+1);
		   					}
						}
					}
				}
		   		
		   		if(keepAwake) {
					stayAwake();
				}
		   		
	   			CompositeImage ci = (CompositeImage) tempImp;
	   			ci.setDisplayMode(IJ.COMPOSITE);
	   			ci.setLuts(newLuts);
	   			
	   			/*
	   			 * Re-apply the label channels' display range on the reassembled image: setLuts above does
	   			 * not carry over the 0..nLabels range set on procImp, so without this the Glasbey colours
	   			 * sit near-black against the full bit-depth range. Uses the exact landing position recorded
	   			 * during reassembly (ciChannelForProcChannel), so it cannot drift from the build loop.
	   			 */
	   			for(int c = 0; c < procImp.getNChannels(); c++){
	   				if(!isLabelChannel [c])	continue;
	   				int max = 1;
	   				for(int t = 0; t < procImp.getNFrames(); t++){
	   					for(int s = 0; s < procImp.getNSlices(); s++){
	   						int idx = procImp.getStackIndex(c+1, s+1, t+1);
	   						ij.process.ImageProcessor lp = procImp.getStack().getProcessor(idx);
	   						for(int i = 0; i < lp.getPixelCount(); i++){
	   							int v = (int) lp.getf(i);
	   							if(v > max)	max = v;
	   						}
	   					}
	   				}
	   				ci.setC(ciChannelForProcChannel [c]);	// exact position recorded during reassembly
	   				ci.setDisplayRange(0, max);
	   			}
	   			
				if(!IJ.saveAsTiff(ci, filePrefix + ".tif")){
					// New in V0.2.1: no report without its image (see the catch after the task loop)
					throw new java.io.IOException("the output image could not be saved as " + filePrefix + ".tif");
				}
				
				// New in V0.2.1: the .tif is saved - from here on, a failure still writes this report, marked as failed.
				// The old report goes now: should the new one fail, no old report describes the new image.
				reportPath = filePrefix + ".txt";
				new java.io.File(reportPath).delete();

				procImp.changes = false;
		   		procImp.close();
		   		tempImp.changes = false;
				tempImp.close();
				ci.changes = false;
				ci.close();	   			
		   	}else{
				/*	New in V0.2.1: Mark the segmented channels in the slice label*/
				markSegmentedChannels(procImp, imp);
				// New in V0.2.1: the channels, as with copies (without copies, every channel keeps its number)
				tp1.append("Channels in output image:");
				for(int c = 0; c < procImp.getNChannels(); c++){
					tp1.append("Channel " + (c+1) + ":	" + "previous channel " + (c+1) + (segmentationMark(c+1) != null ? " (segmented)" : ""));
				}
				if(!IJ.saveAsTiff(procImp, filePrefix + ".tif")){
					// New in V0.2.1: no report without its image (see the catch after the task loop)
					throw new java.io.IOException("the output image could not be saved as " + filePrefix + ".tif");
				}
				// New in V0.2.1: the .tif is saved - from here on, a failure still writes this report, marked as failed.
				// The old report goes now: should the new one fail, no old report describes the new image.
				reportPath = filePrefix + ".txt";
				new java.io.File(reportPath).delete();

				procImp.changes = false;
				procImp.close();
		   	}
		   	
			// New V0.2.1: Write every NOTE and ERROR of this image, as shown during the run, into the txt file
		   	appendNotes(tp1, task + 1);
		   	
		   	addFooter(tp1, startDate);
		   	
			// New in V0.2.1: the report is complete only if it was written - a later failure must not replace it
			reportWritten = writeTextFile(filePrefix + ".txt", tp1.getText());
			if(!reportWritten)	warnIfOldReportStays(filePrefix + ".txt", task);


			progress.updateBarText("Finished ...");
		   
			
			/******************************************************************
			*** 							Finish							***	
			*******************************************************************/	
			System.gc();
			break running;				
		}}catch(Throwable e){
			// New in V0.2.1: a cancelled macro or a stopped thread ends the run, after the clean-up below
			rethrowIfRunEnds(e);
			// New in V0.2.1: reported after the clean-up, which first frees the work copies (after an OutOfMemoryError,
			// the report needs that memory)
			failure = e;
		}finally{
			/*	New in V0.2.1: one clean-up per image, after success and failure alike. It closes only what this task opened or
			 *	created - the work copies, and the input when it was opened from a file or copied from a virtual stack - never
			 *	the user's own open images. */
			closeAfterTask(tempImp);
			closeAfterTask(procImp);
			if(imp != null){
				imp.unlock();
				if(selectedTaskVariant.equals(taskVariant[1]) || isVirtual){
					closeAfterTask(imp);
				}
			}
		}
		if(failure != null){
			/*
			 * New in V0.2.1: an error in one image no longer ends the batch. Before this,
			 * the task loop had no catch, so an uncaught exception or error (e.g.
			 * OutOfMemoryError) skipped every remaining image without a message. A report
			 * is written only for a saved image (reportPath) whose report is not complete
			 * yet (reportWritten): a new .txt next to an old .tif would describe the wrong
			 * image. Reported after the clean-up, in its own try: if reporting fails as
			 * well, the batch still goes on.
			 */
			try{
				String outcome = " This image was not processed - no output was written.";
				if(reportWritten)	outcome = " The image and its report were saved before the error.";
				else if(reportPath != null)	outcome = " The image was saved, but its report could not be completed - the report says so.";
				progress.notifyMessage("Task " + (task + 1) + "/" + tasks + ": processing failed (" + failure + ")." + outcome
						+ "\nDetailed message:\n" + stackTraceToString(failure), ProgressReporter.ERROR);
				if(reportPath != null && !reportWritten){
					if(!writeTextFile(reportPath,
							"Processing of " + name[task] + " FAILED after the image was saved, so this report is incomplete."
									+ "\nError: " + failure + "\n" + stackTraceToString(failure))){
						warnIfOldReportStays(reportPath, task);
					}
				}
			}catch(Throwable e){
				rethrowIfRunEnds(e);
				// e.g. out of memory again: the batch still goes on
				IJ.log(PLUGIN_NAME + ": task " + (task+1) + " failed (" + failure + "), and the failure could not be reported (" + e + ").");
			}
		}
		progress.updateBarText("finished!");
		progress.setBar(1.0);
		progress.moveTask(task);
	}}finally{
		processingDone = true;
		Recorder.record = recordPref;
		Prefs.blackBackground = backgroundPref;		
	}	
} finally {
	//set safeguard for dual runs off
	runInProgress = false;
}
}

/**
 * New V0.2.1: the ONE message for a settings file that cannot be loaded. Every problem importSettings finds stops the
 * loading, so a file never gives more than one; the message names the file, which the messages before did not.
 */
private void importProblem(File settingsFile, String problem){
	IJ.error(PLUGIN_NAME + " - settings file", "The settings could not be loaded from\n" + settingsFile.getPath()
		+ "\n \n" + problem);
}

/**
 * New V0.2.1: the lines importSettings writes for every setting it reads (about 30 per file) go to the Log only in
 * ImageJ's debug mode (Edit > Options > Misc..., in a macro setOption("DebugMode", true)). They are for finding a
 * reading problem; for everyone else one summary line at the end of importSettings says what was loaded.
 */
private void logImport(String line){
	if(IJ.debugMode)	IJ.log(line);
}

/** New V0.2.1: the refusal of a settings file whose block lacks a line where it is expected (importProblem). */
private static String missingLine(String block, String line){
	return "The " + block + " settings have no \"" + line + "\" line where it is expected.\nNo preferences were loaded.";
}

/** New V0.2.1: the refusal of a settings file that ends before a line of a block (importProblem). */
private static String endsBefore(String line){
	return "The file ends before the \"" + line + "\" line: it may be cut off.\nNo preferences were loaded.";
}

/**
 * Settings files written before V0.2.1 do not record whether the thresholds of a HYSTERESIS channel were
 * determined for every time step separately. Those versions wrote the line "Every time step separately segmented." only
 * for the plain threshold methods, so such a channel loaded with the default (not separately) without a word.
 *
 * CANNY 3D thresholded every time step separately in those versions, whatever the setting. So a CANNY 3D channel loads
 * with the setting on, which reproduces those results; warnOlderVersion notes it.
 * 
 * In GUI mode, a dialog asks for the setting, as CiliaQ does for parameters that older files lack. In a macro, a warning says
 * that the default is used (Log, and the report's "Notes and errors"). With two CUSTOM thresholds nothing is determined
 * per time step, so those channels are not asked.
 * 
 * New in V0.2.1 
 * 
 * @param version	the file's "Plug-in version", e.g. "V0.2.0"
 * @return false if the dialog was cancelled
 */
private boolean askMissingTimeStepSetting(String version){
	if(!versionBefore(version, 0, 2, 1)) {
		return true;
	}
	
	for(int c = 0; c < chosenAlgorithms.length; c++){
		if(chosenAlgorithms [c].equals("CANNY 3D")){
			separateTimesteps [c] = true;
		}
	}
	
	// Find channels that are using a hysteresis threshold
	java.util.ArrayList<Integer> missing = new java.util.ArrayList<Integer>();
	for(int c = 0; c < chosenAlgorithms.length; c++){
		if(chosenAlgorithms [c].equals("HYSTERESIS threshold")
				&& !(chosenLowAlg [c].equals(hystAlgorithms [0]) && chosenHighAlg [c].equals(hystAlgorithms [0]))){
			missing.add(c);
		}
	}
	if(missing.isEmpty()) {
		return true;
	}
	
	if(IJ.macroRunning() || GraphicsEnvironment.isHeadless()){
		for(int c : missing){
			addMacroWarning("channel " + channelIDs [c] + ": the settings file (" + version + ") does not record whether the"
					+ " hysteresis thresholds were determined for every time step separately; files before V0.2.1 do not write it."
					+ " The default is used: one threshold pair for all time steps.");
		}
		return true;
	}
	
	GenericDialog gd = new GenericDialog(PLUGIN_NAME + " - missing setting");
	gd.setInsets(0,0,0);	gd.addMessage("ATTENTION", SUB_HEADING_FONT);
	gd.setInsets(0,0,0);	gd.addMessage("You loaded settings from a file created with " + PLUGIN_NAME + " " + version + "."
			+ "\nFiles from versions before V0.2.1 do not record whether hysteresis thresholds were determined"
			+ "\nfor every time step separately. Define it here. It matters only for time-lapse images.", INSTRUCTIONS_FONT);
	gd.setInsets(20,0,0);	gd.addMessage("Define missing parameter:", SUB_HEADING_FONT);
	for(int c : missing){
		gd.setInsets(0,0,0);	gd.addCheckbox("Channel " + channelIDs [c] + ": threshold every time step independently", separateTimesteps [c]);
	}
	gd.showDialog();
	if(gd.wasCanceled()) {
		return false;
	}
	for(int c : missing){
		separateTimesteps [c] = gd.getNextBoolean();
	}
	return true;
}

/**
 * @return the CANNY 3D channels, e.g. "channel 3" or "channels 1, 3", or null if there is none.
 * New in V0.2.1
 * */
private String cannyChannelList(){
	String s = null;
	int n = 0;
	for(int c = 0; c < chosenAlgorithms.length; c++){
		if(chosenAlgorithms [c].equals("CANNY 3D")){
			s = (s == null ? "" : s + ", ") + channelIDs [c];
			n++;
		}
	}
	return s == null ? null : (n > 1 ? "channels " : "channel ") + s;
}

/**
 * @return the CANNY 3D channels with a threshold of type "Custom Value", as cannyChannelList, or null if there is none.
 * */
private String cannyCustomChannelList(){
	String s = null;
	int n = 0;
	for(int c = 0; c < chosenAlgorithms.length; c++){
		if(chosenAlgorithms [c].equals("CANNY 3D") && cannySettings [c] != null
				&& (cannySettings [c].customValueForLowThreshold() || cannySettings [c].customValueForHighThreshold())){
			s = (s == null ? "" : s + ", ") + channelIDs [c];
			n++;
		}
	}
	return s == null ? null : (n > 1 ? "channels " : "channel ") + s;
}

/**
 * Warn about settings loading from a file of a version before V0.2.1
 * and the differences in how they processed images compared to this
 * version.
 * 
 * New in V0.2.1
 *
 * @param version the file's "Plug-in version", e.g. "V0.2.0"
 * @return false if the dialog was cancelled
 */
private boolean warnOlderVersion(String version){
	olderVersionNote = null;	// the note belongs to the file just read
	if(!versionBefore(version, 0, 2, 1)) {
		return true;
	}
	olderVersionNote = "the settings come from a file of " + PLUGIN_NAME + " " + version + ". V" + PLUGIN_VERSION
			+ " computes some results differently, e.g. the thresholds per slice, of a projection and of 2D images: V"
			+ PLUGIN_VERSION + " determines them as ImageJ's Threshold dialog does; earlier versions determined them one histogram"
			+ " bin lower when run with ImageJ 1.54g (October 2023) or later (for 16- and 32-bit images a bin can span many"
			+ " intensities). So the results can differ from those of " + version + ". To reproduce those exactly, use "
			+ version + " with the ImageJ version they were made with (files of V0.2.0 or later record it). Do not merge"
			+ " these results with results of earlier versions.";
	
	String canny = cannyChannelList();
	if(canny != null){
		olderVersionNote += " CANNY 3D (" + canny + "): 'threshold every time step independently' was switched on,"
				+ " since earlier versions thresholded every time step independently with CANNY 3D.";
	}
	
	String cannyCustom = cannyCustomChannelList();
	if(cannyCustom != null){
		olderVersionNote += " CANNY 3D (" + cannyCustom + "): earlier versions did not apply thresholds of type 'Custom Value'"
				+ " (V0.2.0 kept the whole channel); V" + PLUGIN_VERSION + " applies them, so the segmentation can differ completely.";
	}
	
	IJ.log(PLUGIN_NAME + ": NOTE - " + olderVersionNote);

	if(IJ.macroRunning() || GraphicsEnvironment.isHeadless()){
		return true;
	}
	
	GenericDialog gd = new GenericDialog(PLUGIN_NAME + " - settings of an earlier version");
	gd.setInsets(0,0,0);	gd.addMessage("ATTENTION", SUB_HEADING_FONT);
	gd.setInsets(0,0,0);	gd.addMessage("You loaded settings from a file created with " + PLUGIN_NAME + " " + version + "."
			+ "\nV" + PLUGIN_VERSION + " computes some results differently, e.g. the thresholds per slice, of a projection"
			+ "\nand of 2D images: V" + PLUGIN_VERSION + " determines them as ImageJ's Threshold dialog does; earlier"
			+ "\nversions determined them one histogram bin lower when run with ImageJ 1.54g (October 2023) or later"
			+ "\n(for 16- and 32-bit images a bin can span many intensities)."
			+ "\nThe results can therefore differ from those of " + version + "; only " + version + ", with the ImageJ version"
			+ "\nthe results were made with, reproduces them exactly (files of V0.2.0 or later record it)."
			+ (canny == null ? "" : "\n\nCANNY 3D (" + canny + "): 'threshold every time step independently' was switched on,"
					+ "\nsince earlier versions thresholded every time step independently with CANNY 3D.")
			+ (cannyCustom == null ? "" : "\n\nCANNY 3D (" + cannyCustom + "): earlier versions did not apply thresholds of type"
					+ "\n'Custom Value' (V0.2.0 kept the whole channel); V" + PLUGIN_VERSION + " applies them, so the segmentation"
					+ "\ncan differ completely.")
			+ "\n\nYou can go on, but do not merge these results with results of earlier versions.", INSTRUCTIONS_FONT);
	gd.setOKLabel("Go on");
	gd.showDialog();
	return !gd.wasCanceled();
}

/**
 * True if a version text such as "V0.2.0" is before major.minor.patch. A text without a readable number
 * counts as before: such a file cannot be shown to hold the newer settings.
 * 
 * New in V0.2.1.
 */
private static boolean versionBefore(String version, int major, int minor, int patch){
	int [] than = {major, minor, patch};
	String [] parts = (version == null ? "" : version.replaceAll("[^0-9.]", "")).split("\\.");
	try{
		for(int i = 0; i < than.length; i++){
			int v = i < parts.length ? Integer.parseInt(parts [i]) : 0;
			if(v != than [i])	return v < than [i];
		}
		return false;
	}catch(NumberFormatException e){
		return true;
	}
}

/**
 * Import settings from existing file

 * Updated for V0.2.0 to handle headless loading
 */
private boolean importSettings() {
	File settingsFile = null;	
	String macroOptions = IJ.macroRunning() ? Macro.getOptions() : null;
	String macroPath = macroValue(macroOptions, "settings");	
	if(macroPath != null){
		settingsFile = new File(macroPath);
		settingsFile = redirectTifToTxt(settingsFile); // Corrects common mistake: user points at the _CQP.tif output instead of the _CQP.txt metadata.
		if(!settingsFile.exists() || !settingsFile.canRead()){
			IJ.error(PLUGIN_NAME + ": cannot read the settings file '" + settingsFile + "'.");
			return false;
		}
		IJ.log(PLUGIN_NAME + ": loading preferences from " + settingsFile);
	}else{
		if(GraphicsEnvironment.isHeadless()){
			IJ.error(PLUGIN_NAME + ": cannot open a file dialog while headless."
					+ " Pass settings=[/path/to/..._CQP.txt] in the macro options.");
			return false;
		}
		java.awt.FileDialog fd = new java.awt.FileDialog((Frame) null, "Select CQP file to load preferences!");
		fd.setDirectory(System.getProperty("user.dir", "."));
		fd.setMultipleMode(false);
		fd.setMode(FileDialog.LOAD);
		fd.setVisible(true);
		// getFiles() is empty when the user cancels - indexing it threw before.
		if(fd.getFiles() == null || fd.getFiles().length == 0){
			return false;
		}
		settingsFile = fd.getFiles()[0];
		settingsFile = redirectTifToTxt(settingsFile); // Corrects common mistake: user points at the _CQP.tif output instead of the _CQP.txt metadata.
		if(!settingsFile.exists() || !settingsFile.canRead()){
			IJ.error(PLUGIN_NAME + ": cannot read the settings file '" + settingsFile + "'.");
			return false;
		}
		IJ.log(PLUGIN_NAME + ": loading preferences from " + settingsFile);
	}

	//read general settings
	logImport("READING PREFERENCES:");
	nChannels = 0;
	try (
		BufferedReader br = new BufferedReader(new FileReader(settingsFile))) {
		String line = "";							
		reading: while(true){
			try{
				line = br.readLine();	
				if(line == null){
					break reading;
				}
			}catch(Exception e){
				break reading;
			}
			
			if(line.contains("Number format:")) {
				// New in V0.2.1: the number format the file was written with (older files keep the current one)
				boolean formatKnown = false;
				for(int i = 0; i < nrFormats.length; i++){
					if(line.contains(nrFormats [i])){
						if(showGUIs && !nrFormats [i].equals(ChosenNumberFormat)){
							// New in V0.2.1: a macro names it in warnKeysIgnoredBySettingsFile; the dialog says it in a line under the choice
							IJ.log(PLUGIN_NAME + ": the settings file's number format (" + nrFormats [i] 
									+ ") replaces the one chosen in the dialog (" + ChosenNumberFormat + ").");
						}
						setNumberFormat(nrFormats [i]);
						formatKnown = true;
					}
				}
				if(!formatKnown && line.startsWith("\tNumber format:")){
					// an unknown name is refused, as in the channel settings
					importProblem(settingsFile, "The file names a number format this version does not know:\n" + line.trim()
							+ "\nNo preferences were loaded.");
					return false;
				}
				logImport("Number format = " + ChosenNumberFormat);
			}
			
			if(line.contains("Segmentation style")) {
				boolean styleKnown = false;
				for(int i = 0; i < intensityVariant.length; i ++) {
					if(line.contains(intensityVariant [i])) {
						chosenImageStyle = intensityVariant [i];
						styleKnown = true;
					}
				}
				if(!styleKnown && line.startsWith("\tSegmentation style:")){
					// New in V0.2.1: an unknown name is refused, not replaced by the default
					importProblem(settingsFile, "The file names a segmentation style this version does not know:\n" + line.trim()
							+ "\nNo preferences were loaded.");
					return false;
				}
				
				// If keep intensity in foreground pixels selected; New in V0.2.1: assigned both ways, since the default is true
				keepIntensities = chosenImageStyle.equals(intensityVariant [0]);

				// New in V0.2.1: True if zero or NaN voxels post processing selected to be always background
				zeroStaysBackground = chosenImageStyle.equals(intensityVariant [2]);

				logImport("Segmentation style = " + chosenImageStyle);
			}
			
			// New in V0.2.1: the settings line (one tab), not any line with these words, e.g. an image name
			if(line.startsWith("	Segmented channel")) {
				nChannels ++;
			}
		}					
	}catch (IOException e) {
		importProblem(settingsFile, "The file could not be read. No preferences were loaded.");
		e.printStackTrace();
		return false;
	}
	
	
	// initialize for nr of channels (switch to new void method in V0.2.0)
	initChannelArrays(nChannels);
	
	/*	New V0.2.1: set where the file ends in the middle of a method's settings ("Reading problem with ..."). Those places
	 *	leave the loop with break reading, and the method then went on to return true - so the run started with the
	 *	settings read so far and DEFAULTS for the rest, e.g. a Canny channel cut off after its Gauss sigma ran with the
	 *	default alpha and thresholds. With the flag, such a file is refused after the loop. */
	boolean truncated = false;
	
	//read individual channel settings
	boolean channelReading = false;
	int actualC = -1;
	String tempString;
	boolean footerRead = false;	// New in V0.2.1: Checking that the file's last section ("Plug-in version:") was read, see below
	String fileVersion = null;	// New in V0.2.1: the version in that section, for askMissingTimeStepSetting
	try (BufferedReader br = new BufferedReader(new FileReader(settingsFile))) {
		String line = "";							
		reading: while(true){
			try{
				line = br.readLine();	
				if(line == null){
					break reading;
				}
			}catch(Exception e){
				break reading;
			}
			
			if(line.startsWith("	Segmented channel")) {
				channelReading = true;
				actualC++;
			}else if(isUnindentedHeader(line) && (
					line.startsWith("Threshold(s) for channel")
					|| line.startsWith("Hysteresis threshold(s) for channel")	// Hysteresis has its own header
					|| line.startsWith("Ridge detection for channel")
					|| line.startsWith("Spot detection for channel")
					|| line.startsWith("Expansion from seeds for channel")
					|| line.startsWith("Mask metrics per segmented channel"))) {
				/*
				 * The PROCESSING section begins here. Its headers are written at column 0 (no leading
				 * tab/space), whereas every per-channel SETTINGS line is indented. Requiring column 0
				 * (via startsWith on a line with no leading whitespace) means these sentinels fire only
				 * on real section headers, not on an indented detail line that merely contains the same
				 * text - which closes the latent trap that left channelReading true through the log.
				 */
				channelReading = false;
			}
			
			if(channelReading){
				if(line.contains("Channel Nr:")){
					tempString = line.substring(line.lastIndexOf("	")+1);
					if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
					channelIDs [actualC] = Integer.parseInt(tempString);
					logImport("C" + actualC + ": channel nr = " + channelIDs [actualC]);
				}
				if(line.contains("Channel duplicated to include a copy of the channel that is not segmented.")){
					includeDuplicateChannel [actualC] = true;
					logImport("C" + actualC + ": duplicate C");
				}
				if(line.contains("Median filter before blurring")){ // New in V0.2.1
					medianFilter [actualC] = true;
					tempString = line.substring(line.lastIndexOf("	")+1);
					if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
					medianRadius [actualC] = Double.parseDouble(tempString);
					logImport("C" + actualC + ": median rad = " + medianRadius [actualC]);
				}
				if(line.contains("Gaussian blur before background removal")){
					preBlur [actualC] = true;
					tempString = line.substring(line.lastIndexOf("	")+1);
					if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
					preBlurRadius [actualC] = Double.parseDouble(tempString);
					logImport("C" + actualC + ": pre-blur rad = " + preBlurRadius [actualC]);
				}
				if(line.contains("Subtract Background:")){
					subtractBackground [actualC] = true;
					tempString = line.substring(line.lastIndexOf("	")+1);
					if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
					subtractBGRadius [actualC] = Double.parseDouble(tempString);
					logImport("C" + actualC + ": sbg rad = " + subtractBGRadius [actualC]);
				}
				if(line.contains("Divide By Background:")){
					divideBackground [actualC] = true;
					tempString = line.substring(line.lastIndexOf("	")+1);
					if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
					divideBGRadius [actualC] = Double.parseDouble(tempString);
					logImport("C" + actualC + ": dbg rad = " + divideBGRadius [actualC]);
				}
				if(line.contains("Additional blur with Gaussian")){
					additionalBlur [actualC] = true;
					tempString = line.substring(line.lastIndexOf("	")+1);
					if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
					additionalBlurRadius [actualC] = Double.parseDouble(tempString);
					logImport("C" + actualC + ": blur rad = " + additionalBlurRadius [actualC]);
				}
				if(line.contains("Every time step separately segmented.")) {
					separateTimesteps [actualC]= true;
					logImport("C" + actualC + ": time steps separately");
				}
				if(line.contains("Automatic thresholds from the full 16-bit histogram")) {
					histogram16bit [actualC] = true;
					logImport("C" + actualC + ": full 16-bit histogram");
				}
				if(line.contains("Stack processing:")){
					// New V0.2.1: methods whose block precedes this line (EXPANSION, FRACTION)
					String sm = matchStackMethod(line);
					if(sm != null)	chosenStackMethods [actualC] = sm;
					else if(!line.contains("not applicable")){
						// New in V0.2.1: an unknown name is refused, not replaced by the default
						importProblem(settingsFile, "The file names a stack handling this version does not know:\n"
								+ line.trim () + "\nNo preferences were loaded.");
						return false;
					}
					logImport("C" + actualC + ": stack m " + chosenStackMethods [actualC]);
				}
				
				if(line.contains("Segmentation method:")){
					if(line.contains("Canny 3D Thresholder")) {
						chosenAlgorithms [actualC] = algorithm [17];
						logImport("C" + actualC + ": segment with " + chosenAlgorithms [actualC]);
						
						cannySettings [actualC] = ProcessSettings.initDefault();
						line = br.readLine();
						if(line == null){importProblem(settingsFile, endsBefore("Gauss sigma")); truncated = true; break reading;}
						if(!line.contains("Gauss sigma:")) {
							importProblem(settingsFile,missingLine("Canny 3D", "Gauss sigma"));
							return false;
						}
						tempString = line.substring(line.lastIndexOf("	")+1);
						if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
						cannySettings [actualC].setGaussSigma(Double.parseDouble(tempString));
						logImport("C" + actualC + ": Gauss " + cannySettings [actualC].getGaussSigma());
						
						line = br.readLine();
						if(line == null){importProblem(settingsFile, endsBefore("Canny alpha")); truncated = true; break reading;}
						if(!line.contains("Canny alpha:")) {
							importProblem(settingsFile,missingLine("Canny 3D", "Canny alpha"));
							return false;
						}
						tempString = line.substring(line.lastIndexOf("	")+1);
						if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
						cannySettings [actualC].setCannyAlpha(Double.parseDouble(tempString));
						logImport("C" + actualC + ": Alpha " + cannySettings [actualC].getCannyAlpha());
						
						line = br.readLine();
						if(line == null){importProblem(settingsFile, endsBefore("Low threshold method")); truncated = true; break reading;}
						if(!line.contains("Low threshold method")) {
							importProblem(settingsFile,missingLine("Canny 3D", "Low threshold method"));
							return false;
						}
						
						//Bug fixed in V0.2.0 (IsoData and IJ_IsoData could be confused with prior method)
						String saved = matchName(line.substring(line.lastIndexOf("	")+1), ProcessSettings.thrAlgorithms);
						if(saved == null){
							// New in V0.2.1: an unknown name is refused, not replaced by the default
							importProblem(settingsFile, "The file names a Canny 3D low threshold method this version does not know:\n"
									+ line.trim() + "\nNo preferences were loaded.");
							return false;
						}
						cannySettings [actualC].setLowThresholdAlgorithm(saved);
						
						if(cannySettings [actualC].getLowThresholdAlgorithm().equals(ProcessSettings.thrAlgorithms[0])) {
							line = br.readLine();
							if(line == null){importProblem(settingsFile, endsBefore("Manually selected low threshold")); truncated = true; break reading;}
							if(!line.contains("Manually selected low threshold:")){
								importProblem(settingsFile, missingLine("Canny 3D", "Manually selected low threshold"));
								return false;
							}
							tempString = line.substring(line.lastIndexOf("	")+1);
							if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
							cannySettings [actualC].setLowThr(Double.parseDouble(tempString));
						}
						logImport("C" + actualC + ": low Thr " + cannySettings [actualC].getLowThresholdAlgorithm());
						
						line = br.readLine();
						if(line == null){importProblem(settingsFile, endsBefore("High threshold method")); truncated = true; break reading;}
						if(!line.contains("High threshold method")) {
							importProblem(settingsFile, missingLine("Canny 3D", "High threshold method"));
							return false;
						}

						//Bug fixed in V0.2.0 (IsoData and IJ_IsoData could be confused with prior method)
						saved = matchName(line.substring(line.lastIndexOf("	")+1), ProcessSettings.thrAlgorithms);
						if(saved == null){
							// New in V0.2.1: an unknown name is refused, not replaced by the default
							importProblem(settingsFile, "The file names a Canny 3D high threshold method this version does not know:\n"
									+ line.trim() + "\nNo preferences were loaded.");
							return false;
						}
						cannySettings [actualC].setHighThresholdAlgorithm(saved);
						
						if(cannySettings [actualC].getHighThresholdAlgorithm().equals(ProcessSettings.thrAlgorithms[0])) {
							line = br.readLine();
							if(line == null){importProblem(settingsFile, endsBefore("Manually selected high threshold")); truncated = true; break reading;}
							if(!line.contains("Manually selected high threshold:")){
								importProblem(settingsFile, missingLine("Canny 3D", "Manually selected high threshold"));
								return false;
							}
							tempString = line.substring(line.lastIndexOf("	")+1);
							if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
							cannySettings [actualC].setHighThr(Double.parseDouble(tempString));
						}
						logImport("C" + actualC + ": High Thr " + cannySettings [actualC].getHighThresholdAlgorithm());
						
					}else if(line.contains("HYSTERESIS threshold")) {
						chosenAlgorithms [actualC] = algorithm [19];
						logImport("C" + actualC + ": segment with " + chosenAlgorithms [actualC]);	
						
						line = br.readLine();
						if(line == null){importProblem(settingsFile, endsBefore("Low threshold method")); truncated = true; break reading;}
						if(!line.contains("Low threshold method")) {
							importProblem(settingsFile, missingLine("hysteresis", "Low threshold method"));
							return false;
						}
						
						//Bug fixed in V0.2.0 (exact match; IsoData/IJ_IsoData substring safety)
						String saved = matchName(line.substring(line.lastIndexOf("	")+1), hystAlgorithms);
						if(saved == null){
							// New in V0.2.1: an unknown name is refused, not replaced by the default
							importProblem(settingsFile, "The file names a hysteresis low threshold method this version does not know:\n"
									+ line.trim() + "\nNo preferences were loaded.");
							return false;
						}
						chosenLowAlg [actualC] = saved;
						
						logImport("C" + actualC + ": Low Thr method" + chosenLowAlg [actualC]);
						if(chosenLowAlg [actualC].equals(hystAlgorithms[0])) {
							line = br.readLine();
							if(line == null){importProblem(settingsFile, endsBefore("Manually selected low threshold")); truncated = true; break reading;}
							if(!line.contains("Manually selected low threshold:")){
								importProblem(settingsFile, missingLine("hysteresis", "Manually selected low threshold"));
								return false;
							}
							tempString = line.substring(line.lastIndexOf("	")+1);
							if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
							customLowThr [actualC] = (Double.parseDouble(tempString));
							logImport("C" + actualC + ": Low Thr " + customLowThr [actualC]);
						}
						
						line = br.readLine();
						if(line == null){importProblem(settingsFile, endsBefore("High threshold method")); truncated = true; break reading;}
						if(!line.contains("High threshold method")) {
							importProblem(settingsFile, missingLine("hysteresis", "High threshold method"));
							return false;
						}
						
						//Bug fixed in V0.2.0 (exact match; IsoData/IJ_IsoData substring safety)
						saved = matchName(line.substring(line.lastIndexOf("	")+1), hystAlgorithms);
						if(saved == null){
							// New in V0.2.1: an unknown name is refused, not replaced by the default
							importProblem(settingsFile, "The file names a hysteresis high threshold method this version does not know:\n"
									+ line.trim() + "\nNo preferences were loaded.");
							return false;
						}
						chosenHighAlg [actualC] = saved;
						
						logImport("C" + actualC + ": High Thr method" + chosenHighAlg [actualC]);
						if(chosenHighAlg [actualC].equals(hystAlgorithms[0])) {
							line = br.readLine();
							if(line == null){importProblem(settingsFile, endsBefore("Manually selected high threshold")); truncated = true; break reading;}
							if(!line.contains("Manually selected high threshold:")){
								importProblem(settingsFile, missingLine("hysteresis", "Manually selected high threshold"));
								return false;
							}
							tempString = line.substring(line.lastIndexOf("	")+1);
							if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
							customHighThr [actualC] = (Double.parseDouble(tempString));
							logImport("C" + actualC + ": High Thr " + customHighThr [actualC]);
						}
						
						if(chosenHighAlg [actualC].equals(hystAlgorithms[0]) && chosenLowAlg [actualC].equals(hystAlgorithms[0])){
							
						}else {
							line = br.readLine();	
							if(line == null){importProblem(settingsFile, endsBefore("Stack processing")); truncated = true; break reading;}
							String smMatch = matchStackMethod(line);
							if(smMatch != null) {
								chosenStackMethods [actualC] = smMatch;
							} else if(line.contains("Stack processing")){
								// New in V0.2.1: an unknown name is refused
								importProblem(settingsFile, "The file names a stack handling this version does not know:\n" + line.trim()
										+ "\nNo preferences were loaded.");
								return false;
							}
							logImport("C" + actualC + ": stack m " + chosenStackMethods [actualC]);	
						}
					}else if(line.contains("CUSTOM threshold")) {
						chosenAlgorithms [actualC] = algorithm [18];
						line = br.readLine();
						if(line == null){importProblem(settingsFile, endsBefore("Custom threshold value")); truncated = true; break reading;}
						if(!line.contains("Custom threshold value:")){
							importProblem(settingsFile, missingLine("CUSTOM threshold", "Custom threshold value"));
							return false;
						}
						tempString = line.substring(line.lastIndexOf("	")+1);
						if(tempString.contains(",") && !tempString.contains("."))	tempString = tempString.replace(",", ".");
						customThr [actualC] = Double.parseDouble(tempString);
						logImport("C" + actualC + ": custom thr" + customThr [actualC]);
					}else if(line.contains("applying intensity threshold based ")) {
						//Bug fixed in V0.2.0 (exact match; IsoData/IJ_IsoData substring safety)
						int s = line.indexOf("based on the ");
						int e = line.indexOf(" threshold algorithm");
						if(s >= 0 && e > s){
							String savedAlg = matchName(line.substring(s + "based on the ".length(), e), algorithm);
							if(savedAlg == null){	// New in V0.2.1: an unknown name is refused, not replaced by the default
								importProblem(settingsFile, "The file names a threshold method this version does not know:\n" + line.trim()
										+ "\nNo preferences were loaded.");
								return false;
							}
							chosenAlgorithms [actualC] = savedAlg;
						}
						logImport("C" + actualC + ": segment with " + chosenAlgorithms [actualC]);	
						
						line = br.readLine();	
						if (line == null) {
							importProblem(settingsFile, endsBefore("Stack processing"));
							truncated = true;
							break reading;
						}
						String smMatch2 = matchStackMethod(line);
						if(smMatch2 != null) {
							chosenStackMethods [actualC] = smMatch2;
						}else if(line.contains("Stack processing")){
							// New in V0.2.1: an unknown name is refused
							importProblem(settingsFile, "The file names a stack handling this version does not know:\n"
								+ line.trim() + "\nNo preferences were loaded.");
							return false;
						}
						logImport("C" + actualC + ": stack m " + chosenStackMethods [actualC]);
					}else if(line.contains(ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME)) {
						chosenAlgorithms [actualC] = ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME;
						logImport("C" + actualC + ": segment with " + chosenAlgorithms [actualC]);
						phansalkarSettings [actualC] =
								ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.initDefault();
						java.util.HashMap<String,String> kv = readIndentedBlock(br);
						ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings ps = phansalkarSettings [actualC];
						ps.radius = blockDouble(kv, "Radius", ps.radius);
						ps.k = blockDouble(kv, "Constant k", ps.k);
						ps.r = blockDouble(kv, "Constant r", ps.r);
						ps.p = blockDouble(kv, "Constant p", ps.p);
						ps.q = blockDouble(kv, "Constant q", ps.q);
						logImport("C" + actualC + ": phansalkar radius=" + ps.radius + " k=" + ps.k);
					}else if(line.contains(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL)
							|| line.contains(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.GLOBAL)) {
						/*	LOCAL IS TESTED FIRST because its name CONTAINS the global one:
						 *	"LOCAL FRACTION of intensity range" contains "FRACTION of intensity range".
						 *	Testing global first would read every local settings file as global. */
						boolean loc = line.contains(
								ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL);
						chosenAlgorithms [actualC] = loc
								? ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL
								: ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.GLOBAL;
						logImport("C" + actualC + ": segment with " + chosenAlgorithms [actualC]);
						fractionSettings [actualC] =
								ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.initDefault();
						java.util.HashMap<String,String> kv = readIndentedBlock(br);
						ciliaQ_Prep_jnh.fraction_threshold.FractionSettings fs = fractionSettings [actualC];
						if(loc){
							fs.fLocal = blockDouble(kv, "Local fraction f", fs.fLocal);
							fs.tileSize = (int) Math.round(blockDouble(kv, "Tile size", fs.tileSize));
							fs.fGlobal = blockDouble(kv, "Global fraction f", fs.fGlobal);
							fs.signalPercentileLocal = blockDouble(kv, "Signal percentile (per tile)",
									fs.signalPercentileLocal);
						}else{
							fs.fGlobal = blockDouble(kv, "Fraction f", fs.fGlobal);
							fs.signalPercentileGlobal = blockDouble(kv, "Signal percentile",
									fs.signalPercentileGlobal);
						}
						fs.bgPercentile = blockDouble(kv, "Background percentile", fs.bgPercentile);
						logImport("C" + actualC + ": fraction f=" + (loc ? fs.fLocal : fs.fGlobal)
								+ " tile=" + fs.tileSize + " bgP=" + fs.bgPercentile);
					}else if(line.contains(RIDGE_DETECTION)) {
						chosenAlgorithms[actualC] = RIDGE_DETECTION;
						logImport("C" + actualC + ": segment with " + chosenAlgorithms[actualC]);
						ridgeSettings[actualC] = ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.initDefault();
						java.util.HashMap<String, String> kv = readIndentedBlock(br);
						ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs = ridgeSettings[actualC];
						String ridgeUnknown = readRidgeBlock(kv, rs);	// New V0.2.1: shared with the seed tool
						if(ridgeUnknown != null){
							importProblem(settingsFile, "The file names a ridge detection setting this version does not know:\n"
									+ ridgeUnknown + "\nNo preferences were loaded.");
							return false;
						}
						logImport("C" + actualC + ": ridge w=" + rs.lineWidth + " sens=" + rs.sensitivity
								+ " minLen=" + rs.minLength + " override=" + rs.advancedOverride
								+ " z=" + rs.zMethodToken() + " copy=" + rs.copyRule + " kink=" + rs.kinkRule
								+ " branch=" + rs.branchRule + " shortPieces=" + rs.shortPiecesToken() + " crossing=" + rs.crossingRule
								+ " parallel=" + rs.parallelRule + " turnRelease=" + rs.turnRelease);
					}else if(line.contains("EXPANSION from seeds")) {
						chosenAlgorithms [actualC] = EXPANSION_SEEDS;
						logImport("C" + actualC + ": segment with " + chosenAlgorithms[actualC]);
						expansionSettings[actualC] = ciliaQ_Prep_jnh.expansion.ExpansionSettings.initDefault();
						java.util.HashMap<String, String> kv = readIndentedBlock(br);
						ciliaQ_Prep_jnh.expansion.ExpansionSettings es = expansionSettings[actualC];
						
						String src = blockValue(kv, "Seed source");
						if (src != null) {
							es.seedSource = matchName(src, ciliaQ_Prep_jnh.expansion.ExpansionSettings.seedSources);
							if (es.seedSource == null) {
								// New in V0.2.1: an unknown name is refused, not replaced by the default
								importProblem(settingsFile, "The file names a seed source this version does not know:\n"
										+ src + "\nNo preferences were loaded.");
								return false;
							}
						}
						
						String lowAlg = blockValue(kv, "Threshold for the object extent");
						if (lowAlg != null)
							es.lowThrAlgorithm = matchName(lowAlg, ciliaQ_Prep_jnh.expansion.ExpansionSettings.lowThrAlgorithms);
						if (es.lowThrAlgorithm == null) {
							importProblem(settingsFile, "The file names a threshold method this version does not know: "
									+ lowAlg + ". No preferences were loaded.");
							return false;
						}
						es.customLowThr = blockDouble(kv, "Manually selected threshold", es.customLowThr);
						es.minPieceSize = (int) Math.round(blockDouble(kv, "Minimum object size after splitting", es.minPieceSize));
						
						/*
						 * Ridge seeds carry the full ridge settings (block "Ridge seed settings:"),
						 * written with the same labels as RIDGE DETECTION, so the same reader applies.
						 */
						String seedRidgeUnknown = readRidgeBlock(kv, es.ridge);
						if(seedRidgeUnknown != null){
							importProblem(settingsFile, "The file names a ridge seed setting this version does not know:\n"
									+ seedRidgeUnknown + "\nNo preferences were loaded.");
							return false;
						}
						String seedAlg = blockValue(kv, "High core seed - seed threshold");
						if (seedAlg != null)
							es.seedThrAlgorithm = matchName(seedAlg, ciliaQ_Prep_jnh.expansion.ExpansionSettings.lowThrAlgorithms);
						if (es.seedThrAlgorithm == null) {
							importProblem(settingsFile, "The file names a threshold method this version does not know: "
									+ seedAlg + ". No preferences were loaded.");
							return false;
						} // New in V0.2.1
						es.customSeedThr = blockDouble(kv, "High core seed - manually selected seed threshold",
								es.customSeedThr);
						es.spotDiameter = blockDouble(kv, "Spot seed - expected diameter", es.spotDiameter);
						es.spotSensitivity = blockDouble(kv, "Spot seed - minimum contrast", es.spotSensitivity);
						logImport("C" + actualC + ": expansion seeds=" + es.seedSource + " low="
								+ es.lowThrAlgorithm + " minPiece=" + es.minPieceSize
								+ (es.seedSource.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_RIDGE)
										? " ridge w=" + es.ridge.lineWidth + " sens=" + es.ridge.sensitivity
												+ " z=" + es.ridge.zMethodToken() + " shortPieces=" + es.ridge.shortPiecesToken() : ""));
					}else if(line.contains("SPOT DETECTION")) {
						chosenAlgorithms [actualC] = SPOT_DETECTION;
						logImport("C" + actualC + ": segment with " + chosenAlgorithms [actualC]);
						spotSettings [actualC] = ciliaQ_Prep_jnh.spot_detection.SpotSettings.initDefault();
						java.util.HashMap<String,String> kv = readIndentedBlock(br);
						ciliaQ_Prep_jnh.spot_detection.SpotSettings ss = spotSettings [actualC];
						ss.diameter = blockDouble(kv, "Expected object diameter", ss.diameter);
						ss.variation = blockDouble(kv, "Diameter variation", ss.variation);
						ss.sensitivity = blockDouble(kv, "Minimum spot contrast", ss.sensitivity);
						ss.scaleRatio = blockDouble(kv, "Scale ratio", ss.scaleRatio);
						ss.autoMinIntensity = blockBoolean(kv, "Auto minimum spot intensity", ss.autoMinIntensity);
						if(!ss.autoMinIntensity){
							ss.minIntensity = blockDouble(kv, "Minimum spot intensity", ss.minIntensity);
						}
						logImport("C" + actualC + ": spot d=" + ss.diameter + " var=" + ss.variation
								+ " min-contrast=" + ss.sensitivity + " autoMin=" + ss.autoMinIntensity);
					}else{
						/*	Previously an unrecognised method line fell through in silence and the
						 *	channel kept whatever chosenAlgorithms happened to hold. Loading a file
						 *	written by a NEWER Preparator into an older one does exactly this, so say so
						 *	instead of segmenting with the wrong method. */
						importProblem(settingsFile, "The file names a segmentation method this version does not know:\n"
								+ line.trim() + "\nNo preferences were loaded.");
						return false;
					}
				}
			}
			
			if(line.contains("Plug-in version:")) {
				footerRead = true;
				fileVersion = line.substring(line.lastIndexOf("V"));
				logImport("Loaded settings stem from a CiliaQ Preparator run with Version " + fileVersion + ".");


				// V0.2.0: note when settings come from a different version than this build.
				if(!fileVersion.equals("V" + PLUGIN_VERSION)){
					IJ.log(PLUGIN_NAME + ": settings were saved by version " + fileVersion
						+ ", this plugin is V" + PLUGIN_VERSION
						+ ". Settings that did not exist in the saved version keep their defaults.");
				}
				
				/**
				 * In Version V0.1.2, bugs in the generic dialog for Canny3D settings have been corrected.
				 * For downwards compatibility, some settings need to be adjusted when reading in an analysis from older versions.
				 * This is done here.
				 */
				if(fileVersion.equals("V0.1.1") || fileVersion.equals("V0.1.0") || fileVersion.equals("V0.0.6") || fileVersion.equals("V0.0.5") || fileVersion.equals("V0.0.4") || fileVersion.equals("V0.0.3") || fileVersion.equals("V0.0.2")) {
					logImport("Detected that setting loaded stems from an older CiliaQ Preparator version (Version " + fileVersion + ")");
					for(int c = 0; c < chosenAlgorithms.length; c++) {
						if(chosenAlgorithms [c].equals(algorithm [17])) {
							String tempLowAlg = cannySettings [c].getLowThresholdAlgorithm();
							String tempHighAlg = cannySettings [c].getHighThresholdAlgorithm();
							
							/*
							 * In versions before V0.1.2, in the Canny settings the algorithm labels were swapped in the generic dialog
							 * Thus, what was entered as indicated left ended up in as indicated right
							 * low thr alg			>		high thr alg
							 * custom value 		>		low thr
							 * high thr alg			>		low thr alg
							 * custom value 		>		high thr
							 * Later in the processing however a low thr alg other than "Custom" would be used as high threshold and vice versa
							 * Before version V0.1.1 import worked fine since loading and writing settings was still correct in these versions.
							 * From version V0.1.2, all labels have been corrected and the bug in the processing has been corrected,
							 * thus, to be compatible with older versions, we need to perform some import corrections.							 *  
							 * */
							if(!tempLowAlg.equals(ProcessSettings.thrAlgorithms[0]) && !tempHighAlg.equals(ProcessSettings.thrAlgorithms[0])) {
								/**
								 * We just need read in algorithms
								 */
								cannySettings [c].setLowThresholdAlgorithm(tempHighAlg);
								cannySettings [c].setHighThresholdAlgorithm(tempLowAlg);
								IJ.log(PLUGIN_NAME + ": channel " + channelIDs [c] + ": low and high threshold methods of Canny 3D swapped to reproduce"
										+ " the results of " + fileVersion + " (now low " + cannySettings [c].getLowThresholdAlgorithm()
										+ ", high " + cannySettings [c].getHighThresholdAlgorithm() + "; see the release notes:"
										+ " https://github.com/hansenjn/CiliaQ_Preparator/releases/tag/v0.1.2).");
							}else if(tempLowAlg.equals(ProcessSettings.thrAlgorithms[0]) && tempHighAlg.equals(ProcessSettings.thrAlgorithms[0])) {
								/**
								 * Nothing needs to be swapped since low and high Thr values were correctly entered and applied
								 */
							}else {
								/**
								 * In this case, one of the threshold values was indicated but not used and instead 0.0 was used, which will likely have completely failed Canny 3D processing.
								 * It is not likely that this ever was used, but to be fully compatible, we will import it correctly.								 * 
								 */
								if(tempLowAlg.equals(ProcessSettings.thrAlgorithms[0]) && !tempHighAlg.equals(ProcessSettings.thrAlgorithms[0])) {
									/** 
									 * Low was set custom and value entered, high was other, value 0.0
									 * Old version consequence: high is custom, high value 0.0, low is SomeAlg, low value someValueButNotStored
									 * Application:
									 * Low thr is some alg and will apply custom alg, which cannot be find - a random conversion to mask will appear
									 * High thr is custom and will apply 0.0
									 * Final consequence, all pixels above 0.0 in EdgeAndSymmetry filtered image will be applied and become 0.0
									 * This setting cannot be reproduced with CiliaQ Preparator of this version since this whole procedure is not reproducible. 
									 */
								}else {
									/**
									 * High was set custom and value entered, low was other, value 0.0
									 * Old version consequence: low is custom, low value 0.0, high is SomeAlg, high value someValueButNotStored
									 * Application:
									 * Low thr is custom and will apply 0.0
									 * High thr is someAlg and will apply custom alg, which cannot be find - a random conversion to mask will appear as high
									 * Outcome unpredictable
									 * Final consequence, unpredictable
									 * This setting cannot be reproduced with CiliaQ Preparator of this version since this whole procedure is not reproducible. 
									 */
								}
								importProblem(settingsFile, "CiliaQ_Preparator cannot import this setting since it is from an older CiliaQ Preparator version (" + fileVersion + ") and running"
										+ "\nCiliaQ_Preparator version " + fileVersion + " with this setting was affected by a bug that has been fixed in version V0.1.2."
										+ "\nYou may only reproduce this setting by running your file in CiliaQ Preparator version " + fileVersion + ", which can be downloaded at"
										+ "\nhttps://github.com/hansenjn/CiliaQ_Preparator/releases/tag/" + fileVersion.toLowerCase() + " and manually installed to your FIJI/ImageJ."
										+ "\nRead more about the bug at the release notes of CiliaQ Preparator version V0.1.2:"
										+ "\nhttps://github.com/hansenjn/CiliaQ_Preparator/releases/tag/v0.1.2");
								return false;
							}
						}						
					}
				}
				
				// New in V0.2.1: files before V0.2.1 do not record "every time step separately" for hysteresis
				if(!askMissingTimeStepSetting(fileVersion)){
					return false;
				}
				
				// New in V0.2.1: results of earlier versions are not reproduced exactly by this version
				if(!warnOlderVersion(fileVersion)){
					return false;
				}
			}			

			
			//New from V0.2.0 check for version.
			if(line.contains("ImageJ version:")){
				String fileIJ = line.substring(line.lastIndexOf("\t")+1).trim();
				String nowIJ  = IJ.getFullVersion();
				if(!fileIJ.equals(nowIJ)){
					IJ.log(PLUGIN_NAME + ": NOTE - the loaded settings file was produced with ImageJ "
						+ fileIJ + ", but you are running ImageJ " + nowIJ + "."
						+ " Auto-threshold results can differ slightly between ImageJ versions.");
				}
			}
		}					
		if(truncated){
			return false;	// New V0.2.1: importProblem has said where the file ends (see the flag)
		}
		if(!footerRead){
			// New in V0.2.1: a file cut off anywhere before its last section, e.g. inside a method's block
			importProblem(settingsFile, "The file ends before its last line (\"Plug-in version: ...\"): it may be cut off,"
					+ " or it is no CiliaQ Preparator settings file.\nNo preferences were loaded.");
			return false;
		}
	}catch (Exception e) {
		// In a macro, importProblem ends the macro (IJ.error throws "Macro canceled"): pass it on, not a second message
		rethrowIfRunEnds(e);
		if(e instanceof IllegalArgumentException){
			// a value that is no number (parseNum, Double.parseDouble), or a switch that is neither true nor false (blockBoolean)
			importProblem(settingsFile, "The file holds a value this version cannot read:\n" + e.getMessage()
					+ "\nNo preferences were loaded.\n"
					+ "\nMore details:"
					+ "\nLocalized message: " + e.getLocalizedMessage()
					+ "\nCause: " + e.getCause() 
					+ "\nDetailed message:"
					+ "\n" + stackTraceToString(e));
			return false;
		}
		importProblem(settingsFile, "The file could not be read (it may be malformed or cut off). No preferences were loaded.");
		e.printStackTrace();
		return false;
	}



	/*	New V0.2.1: one line for the whole file, instead of one per setting (those only in debug mode, see logImport). */
	String loaded = "";
	for(int c = 0; c < channelIDs.length; c++){
		loaded += (c == 0 ? "" : "; ") + "channel " + channelIDs [c] + " " + chosenAlgorithms [c];
	}
	IJ.log(PLUGIN_NAME + ": settings loaded for " + channelIDs.length + " channel(s): " + loaded);
	return true;
}



/**
 * New in V0.2.0:
 * If a user selected a CiliaQ Preparator output image ("..._CQP.tif") instead of the
 * matching metadata file ("..._CQP.txt"), redirect to the .txt if it exists next to it.
 * Otherwise returns the original file unchanged. Added in V0.2.0.
 */
private File redirectTifToTxt(File chosen){
	if(chosen == null) return chosen;
	String path = chosen.getPath();
	String lower = path.toLowerCase();
	if(lower.endsWith(".tif") || lower.endsWith(".tiff")){
		String txtPath = path.substring(0, path.lastIndexOf(".")) + ".txt";
		File txt = new File(txtPath);
		if(txt.exists() && txt.canRead()){
			IJ.log(PLUGIN_NAME + ": you selected an image (" + chosen.getName()
				+ "); loading the matching metadata file instead (" + txt.getName() + ").");
			return txt;
		}
	}
	return chosen;
}

/**
 * @return the raw text after "<key>=" in the macro options, or null if the key is absent.
 * Handles bracketed values ("key=[a b c]"), the "//[" / "//]" form the ImageJ recorder
 * sometimes emits, and a key that sits at the very end of the option string.
 * 
 * Added for version v0.2.0 (August 2026)
 * 
 * Modification in v0.2.1:
 *	Read the value of "key=..." out of a macro option string.
 *
 *	Reason for the check when the key is not found: this plugin has two kinds of macro option. Ones with
 *	a value, "c1-ridge-width=6", are read HERE. Bare flags with no value, "c1-ridge-no-crossings", are read
 *	with macroFlag. A key that needs a value but is written without one ("c1-ridge-width") is not found,
 *	because this method looks for "key=", so its setting would be ignored without a word. This method
 *	throws a macro warning instead.
 */
private String macroValue(String options, String key){
	if(options == null) return null;
	
	// Locate the first occurrence of "key=".
	int at = options.indexOf(key + "=");
	
	// Guard against a key that is the end of a longer key, e.g. "nr=" inside "c1-nr=".
	// A valid key must either start the string or be preceded by a space;
	// if the match sits mid-token, keep searching for the next occurrence.
	while(at > 0 && options.charAt(at - 1) != ' '){
		at = options.indexOf(key + "=", at + 1);
	}
	
	// Key not present (either never found, or only ever found mid-token).
	if(at < 0){
		/*
		 * Before giving up: is the key there without a value, as a bare flag? Then the macro wrote a value key
		 * without its value, and the setting is ignored: say so. The warning reaches both the log and the
		 * metadata file via macroWarnings.
		 */
		if(macroFlag(options, key)){
			String m = "'" + key + "' needs a value (" + key + "=...) - written without one, it was ignored";
			addMacroWarning(m);
		}
		return null;
	}
	
	// Everything after the '=' of this key. The value is the start of this substring.
	String rest = options.substring(at + key.length() + 1);
	
	// Case 1: bracketed value "key=[a b c]" - used whenever the value can contain spaces.
	// Return the text between the brackets. A missing closing ']' means a malformed
	// option string, so return null rather than risk an out-of-range substring.	
	if(rest.startsWith("[")){
		int close = rest.indexOf("]");
		return close < 0 ? null : rest.substring(1, close);
	}
	
	// Case 2: the recorder sometimes wraps values as "key=//[a b c//]" instead of
	// square brackets. Handle that form the same way, stripping the 3-char markers.
	if(rest.startsWith("//[")){
		int close = rest.indexOf("//]");
		return close < 0 ? null : rest.substring(3, close);
	}
	
	// Case 3: an unbracketed value ends at the next space. If there is no further space,
	// the key is the last token in the string, so the value runs to the end.
	int space = rest.indexOf(" ");
	return space < 0 ? rest : rest.substring(0, space);
}

/**
 * Read a numeric macro option and parse it as a double.
 *
 * Looks the key up via {@link #macroValue}. If the key is absent or its value is empty,
 * the fallback is returned unchanged. German-style decimals ("0,5") are normalised to a
 * dot before parsing, but only when there is no dot already, so a grouped value is not
 * corrupted. If the text is present but not a valid number, a message is logged and the
 * fallback is used rather than throwing.
 *
 * @param options  the full macro option string (may be null)
 * @param key      the option name, without the trailing '='
 * @param fallback the value to use if the key is missing, empty, or unparseable
 * @return the parsed value, or fallback
 */
private double macroDouble(String options, String key, double fallback){
	String text = macroValue(options, key);
	if(text == null || text.length() == 0) return fallback;
	if(text.contains(",") && !text.contains(".")) text = text.replace(",", ".");
	try{ return Double.parseDouble(text); }
	catch(NumberFormatException e){
		addMacroWarning("could not read '" + key + "=" + text + "' as a number - using " + fallback);
		return fallback;
	}
}

/**
 * Read a numeric option and return it as an int.
 *
 * Delegates to {@link #macroDouble} and rounds the result to the nearest integer, so that
 * a value recorded with a decimal part (e.g. "3.0") still reads back correctly. Shares all
 * of macroDouble's tolerance: missing or empty values fall back, a malformed one with a macro warning.
 *
 * @param options  the full macro option string (may be null)
 * @param key      the option name, without the trailing '='
 * @param fallback the value to use if the key is missing, empty, or unparseable
 * @return the rounded integer value, or fallback
 */
private int macroInt(String options, String key, int fallback){
	return (int) Math.round(macroDouble(options, key, fallback));
}

/** True if the line has no leading whitespace, i.e. it is a column-0 section header rather than an
 *  indented detail line. Settings detail lines are always tab-indented; processing-section headers
 *  are not, so this distinguishes "end of the settings block" from text that merely contains a header
 *  phrase. */
private static boolean isUnindentedHeader(String line){
	return line.length() > 0 && line.charAt(0) != '	' && line.charAt(0) != ' ';
}

/**
 * Test whether a flag such as "c1-duplicate" or "keep-awake" is on in the macro options. A flag is on when it is written:
 * 	- alone ("c1-duplicate"), as the recorder writes it;
 * 	- as key=true, in any case and with or without brackets ("c1-duplicate=TRUE", "c1-duplicate=[true]").
 * 
 * It is off when it is absent or written as key=false. Any other value, e.g. "c1-duplicate=yes", is reported as a macro
 * warning and read as off, so a typo cannot switch an option on without a word.
 * 
 * New in V0.2.1: the key=true and key=false forms. In v0.2.0, "c1-duplicate=true" was read as off without a message.
 * Since hand-written and LLM-written macros often write flags this way, such a macro now runs as its text says, e.g.
 * "c1-ridge-dark=true" really detects dark lines.
 *
 * The flag is matched only as a whole option: the option string is padded with spaces, and the flag is searched as
 * " key " or " key=". Since one flag name can end inside another, this keeps e.g. "c1-preblur" from switching on
 * "c1-blur".
 *
 * Absent and key=false both return false. For a flag that is on by default, use macroFlagFalse to tell them apart.
 *
 * @param options	the full macro option string (may be null)
 * @param key		the flag name, e.g. "c1-duplicate"
 * @return true if the flag is written alone or as key=true; false if it is absent, set to false or not understood
 */
private boolean macroFlag(String options, String key){
	if(options == null) return false;
	String padded = " " + options + " ";
	if(padded.contains(" " + key + " "))	return true;
	
	// The key=value form: only true and false are understood (see above)
	String v = flagValue(padded, key);
	if(v == null)	return false;
	if(v.equalsIgnoreCase("true"))	return true;
	if(!v.equalsIgnoreCase("false")){
		addMacroWarning("'" + key + "=" + v + "' is not understood: write the flag alone,"
				+ " or as " + key + "=true or " + key + "=false - read as off");
	}
	return false;
}

/** New in V0.2.1: true if a flag is explicitly set to false ("key=false"), for flags that are on by default. */
private boolean macroFlagFalse(String options, String key){
	if(options == null) return false;
	String v = flagValue(" " + options + " ", key);
	return v != null && v.equalsIgnoreCase("false");
}

/** New in V0.2.1: the value of " key=value " in a space-padded option string (brackets removed), or null. */
private static String flagValue(String padded, String key){
	int at = padded.indexOf(" " + key + "=");
	if(at < 0)	return null;
	int from = at + key.length() + 2;
	return padded.substring(from, padded.indexOf(' ', from)).replace("[", "").replace("]", "");
}


/**
 * New in V0.2.1: with settings=[file], every per-channel setting comes from the file and the other keys are not read;
 * name them, so a macro that also passes e.g. c1-method=[Otsu] is not silently run with the file's method.
 */
private void warnKeysIgnoredBySettingsFile(String options){
	// the file's "Number format:" line overrides number-format=, so it is named then; files without the line keep the macro's
	boolean fileHasFormat = false;
	try{
		// the file importSettings reads: a _CQP.tif stands for its _CQP.txt (redirectTifToTxt); line by line, not the whole file
		File f = new File(macroValue(options, "settings"));
		String p = f.getPath(), lower = p.toLowerCase();
		if((lower.endsWith(".tif") || lower.endsWith(".tiff")) && new File(p.substring(0, p.lastIndexOf(".")) + ".txt").exists()){
			f = new File(p.substring(0, p.lastIndexOf(".")) + ".txt");
		}
		if(f.getPath().toLowerCase().endsWith(".txt")){
			try(BufferedReader r = new BufferedReader(new FileReader(f))){
				for(String l = r.readLine(); l != null && !fileHasFormat; l = r.readLine()){
					fileHasFormat = l.contains("Number format:");
				}
			}
		}
	}catch(Exception e){
		// an unreadable file is reported where it is read; here it only decides the warning
		fileHasFormat = false;
	}
	java.util.List<String> ignored = new java.util.ArrayList<String>();
	for(String k : macroKeys(options)){
		if(k.equals("settings") || k.equals("process") || k.equals("output") || k.equals("keep-awake"))	continue;
		if(k.equals("number-format") && !fileHasFormat)	continue;
		ignored.add(k);
	}
	if(!ignored.isEmpty()){
		addMacroWarning("settings=[...] supplies the settings, so these keys were not read: " + String.join(", ", ignored));
	}
}

/** New in V0.2.1: the keys of a macro option string ("key=value", "key=[a b]", "key=//[a b//]", bare flags), in order. */
private static java.util.List<String> macroKeys(String options){
	java.util.List<String> keys = new java.util.ArrayList<String>();
	if(options == null)	return keys;
	int i = 0, n = options.length();
	while(i < n){
		while(i < n && options.charAt(i) == ' ')	i++;
		int start = i;
		while(i < n && options.charAt(i) != ' ' && options.charAt(i) != '=')	i++;
		if(i > start)	keys.add(options.substring(start, i));
		if(i < n && options.charAt(i) == '='){
			i++;
			if(options.startsWith("[", i)){
				int close = options.indexOf(']', i);
				i = close < 0 ? n : close + 1;
			}else if(options.startsWith("//[", i)){
				int close = options.indexOf("//]", i);
				i = close < 0 ? n : close + 3;
			}else{
				while(i < n && options.charAt(i) != ' ')	i++;
			}
		}
	}
	return keys;
}

/**	Log a macro problem and keep it for the progress reporter and the metadata file (once per text). */
private void addMacroWarning(String msg){
	IJ.log(PLUGIN_NAME + ": " + msg);
	if(macroWarnings == null)	macroWarnings = new java.util.ArrayList<String>();
	if(!macroWarnings.contains(msg))	macroWarnings.add(msg);
}

/**
 * Read an option whose value must be one of a fixed set of allowed strings.
 *
 * Resolution happens in three passes:
 *   1. If the key is absent, the fallback is returned immediately.
 *   2. An exact match against the allowed list is preferred.
 *   3. Failing that, a unique substring match is accepted, so abbreviations still work
 *      (e.g. "projection" for the maximum-projection label). If the substring matches more than
 *      one allowed value it is treated as ambiguous and rejected.
 * If nothing matches, a message is logged and the fallback is returned, so an unknown or
 * ambiguous value degrades gracefully instead of failing the run.
 *
 * @param options  the full macro option string (may be null)
 * @param key      the option name, without the trailing '='
 * @param allowed  the permitted values (typically one of the plugin's choice arrays)
 * @param fallback the value to use if the key is missing or unresolvable
 * @return the matched allowed value, or fallback
 */
private String macroChoice(String options, String key, String [] allowed, String fallback){
	String text = macroValue(options, key);
	if(text == null) return fallback;
	for(int i = 0; i < allowed.length; i++){
		if(allowed[i].equals(text)) return allowed[i];
	}
	// Second pass: accept a unique substring, so abbreviations still work.
	String hit = null;
	for(int i = 0; i < allowed.length; i++){
		if(allowed[i].contains(text)){
			if(hit != null){ hit = null; break; }
			hit = allowed[i];
		}
	}
	if(hit != null) return hit;
	
	/*	Case does not matter ("custom threshold", "otsu"): the same two passes ignoring case,
	 *	only after the case-sensitive passes found nothing, so every value that matched before
	 *	still gives the same result. */
	for(int i = 0; i < allowed.length; i++){
		if(allowed[i].equalsIgnoreCase(text)) return allowed[i];
	}
	String low = text.toLowerCase(Locale.ROOT);
	for(int i = 0; i < allowed.length; i++){
		if(allowed[i].toLowerCase(Locale.ROOT).contains(low)){
			if(hit != null){ hit = null; break; }
			hit = allowed[i];
		}
	}
	if(hit != null) return hit;
	
	/*
	 * Fixing that an unrecognised macro value was reported to IJ.log ONLY, which nobody reads during a batch
	 * run, so a typo in a macro silently changed the method and the run looked successful. Now: We collect it
	 * and surface it through the progress reporter and the metadata file once the run starts.
	 */
	String msg = "unknown value for '" + key + "': '" + text + "' - using '" + fallback + "' instead";
	addMacroWarning(msg);
	
	return fallback;
}

/** Allocate every per-channel array. Called before any route fills them in. */
private void initChannelArrays(int n){
	channelIDs = new int [n];
	includeDuplicateChannel = new boolean [n];	Arrays.fill(includeDuplicateChannel, false);
	
	// New param in V0.2.1
	medianFilter = new boolean [n];				Arrays.fill(medianFilter, false);
	medianRadius = new double [n];				Arrays.fill(medianRadius, 1.0);
	
	// New params in V0.2.0
	preBlur = new boolean [n];					Arrays.fill(preBlur, false);
	preBlurRadius = new double [n];				Arrays.fill(preBlurRadius, 2.0);
	
	subtractBackground = new boolean [n];		Arrays.fill(subtractBackground, false);
	subtractBGRadius = new double [n];			Arrays.fill(subtractBGRadius, 10.0);
	
	// Initialized from V0.2.0 on  - before remained uninitialized
	divideBackground = new boolean [n];			Arrays.fill(divideBackground, false);
	divideBGRadius = new double [n];			Arrays.fill(divideBGRadius, 3.0);
	additionalBlur = new boolean [n];			Arrays.fill(additionalBlur, false);
	additionalBlurRadius = new double [n];		Arrays.fill(additionalBlurRadius, 0.5);
	
	chosenAlgorithms = new String [n];			Arrays.fill(chosenAlgorithms, "RenyiEntropy");
	customThr = new double [n];
	chosenStackMethods = new String [n];		Arrays.fill(chosenStackMethods, STACK_MIP);
	separateTimesteps = new boolean [n];		Arrays.fill(separateTimesteps, false);
	histogram16bit = new boolean [n];			Arrays.fill(histogram16bit, false);

	
	cannySettings = new ProcessSettings [n];
	
	// New methods from V0.2.1 on
	ridgeSettings = new ciliaQ_Prep_jnh.ridge_detection.RidgeSettings [n];
	spotSettings = new ciliaQ_Prep_jnh.spot_detection.SpotSettings [n];
	pendingRidgeLabels = new ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.Result [n][];
	pendingRidgeChannel = new int [n];
	expansionSettings = new ciliaQ_Prep_jnh.expansion.ExpansionSettings [n];
	fractionSettings = new ciliaQ_Prep_jnh.fraction_threshold.FractionSettings [n];
	maskVoxelCount = new long [n];				// zero-intensity loss warning
	zeroIntensityVoxelCount = new long [n];
	infiniteVoxelCount = new long [n];
	phansalkarSettings = new ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings [n];
	pendingExpansionLabels = new int [n][][];
	pendingExpansionChannel = new int [n];
	pendingExpansionMax = new int [n];
	
	//Hysteresis settings
	customLowThr = new double [n];
	customHighThr = new double [n];
	chosenLowAlg = new String [n];				Arrays.fill(chosenLowAlg, "Triangle");
	chosenHighAlg = new String [n];				Arrays.fill(chosenHighAlg, "Otsu");
}

/**
 * Show dialogs to enter settings
 * */
private boolean enterSettings() {
	//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&
	//-------------------------GenericDialog--------------------------------------
	//&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&&
	
	//show Dialog-----------------------------------------------------------------
	GenericDialog gd = new GenericDialog(PLUGIN_NAME + " on " + System.getProperty("os.name") + " - set parameters");	
	gd.addHelp("https://github.com/hansenjn/CiliaQ#user-guide--manual");
		
	//.setInsets(top, left, bottom)
	gd.setInsets(0,0,0);	gd.addMessage(PLUGIN_NAME + ", Version " + PLUGIN_VERSION + ", \u00a9 2019-2026 JN Hansen", SUPER_HEADING_FONT);
	gd.setInsets(5,0,0);	gd.addMessage("Channel to be segmented (i.e. reconstruction channel for CiliaQ)", HEADING_FONT);	
	gd.setInsets(0,0,0);	gd.addNumericField("Channel Nr (>= 1 & <= nr of channels)", channelIDs[0], 0);
	gd.setInsets(0,0,0);	gd.addCheckbox("Include also an unsegmented copy of the channel", includeDuplicateChannel [0]);
	gd.setInsets(0,0,0);	gd.addCheckbox("1. Remove speckles with median filter - radius (px)", medianFilter [0]);
	gd.setInsets(-23,100,0);	gd.addNumericField("", medianRadius[0], 2);
	gd.setInsets(0,0,0);	gd.addCheckbox("2. Smooth with Gaussian blur - radius", preBlur [0]);
	gd.setInsets(-23,100,0);	gd.addNumericField("", preBlurRadius[0], 2);
	gd.setInsets(0,0,0);	gd.addCheckbox("3. Subtract Background before segmentation - radius", subtractBackground [0]);
	gd.setInsets(-23,100,0);	gd.addNumericField("", subtractBGRadius[0], 2);
	gd.setInsets(0,0,0);	gd.addCheckbox("4. Divide by Background before segmentation - radius", divideBackground [0]);
	gd.setInsets(-23,100,0);	gd.addNumericField("", divideBGRadius[0], 2);
	gd.setInsets(0,0,0);	gd.addCheckbox("5. Smooth with Gaussian blur - radius", additionalBlur [0]);
	gd.setInsets(-23,100,0);	gd.addNumericField("", additionalBlurRadius[0], 2);
	gd.setInsets(0,0,0);	gd.addChoice("6. Segmentation method", algorithm, chosenAlgorithms[0]);
	
	gd.setInsets(0,0,0);	gd.addMessage("Most methods open a second dialog for their own settings after"
			+ " pressing OK (exceptions: plain threshold algorithms & 'CUSTOM threshold').", INSTRUCTIONS_FONT);	
	gd.setInsets(0,0,0);	gd.addNumericField("If 'CUSTOM threshold' was selected, specify threshold here", customThr[0], 2);
	gd.setInsets(0,0,0);	gd.addChoice("Stack handling (not used by CANNY, PHANSALKAR, RIDGE, SPOT): ", stackMethod, chosenStackMethods[0]);	
	gd.setInsets(0,0,0);	gd.addCheckbox("Threshold every time step independently", separateTimesteps [0]);

	// New in V0.2.1
	gd.setInsets(5,0,0);
	gd.addCheckbox("Automatic threshold from the full 16-bit histogram (advanced, automatic thresholds only)", histogram16bit [0]);
	gd.setInsets(0,0,0);
	gd.addMessage("(16-bit images, automatic methods only. Slow: Huang (about a minute per plane), Intermodes, Minimum)", INSTRUCTIONS_FONT);
	
	gd.setInsets(5,0,0);
	gd.addNumericField("Segment more channels (e.g., basal body channel):", 0, 0);
	gd.setInsets(0,0,0);
	gd.addMessage("(Indicate how many more channels you aim to segment -> more dialogs will appear next to enter settings for them)", INSTRUCTIONS_FONT);
	
	gd.setInsets(5,0,0);	gd.addMessage("GENERAL SETTINGS:", HEADING_FONT);	
	gd.setInsets(5,0,0);	gd.addChoice("Segmentation style: ", intensityVariant, intensityVariant [0]);
			
	gd.showDialog();
	//show Dialog-----------------------------------------------------------------

	//read and process variables--------------------------------------------------	

	{
		int channelIDTemp = (int) gd.getNextNumber();
		boolean includeDuplicateChannelTemp = gd.getNextBoolean();
		boolean medianFilterTemp = gd.getNextBoolean();
		double medianRadiusTemp = (double) gd.getNextNumber();
		boolean preBlurTemp = gd.getNextBoolean();
		double preBlurRadiusTemp = (double) gd.getNextNumber();
		boolean subtractBackgroundTemp = gd.getNextBoolean();
		double subtractBGRadiusTemp = (double) gd.getNextNumber();
		boolean divideBackgroundTemp = gd.getNextBoolean();
		double divideBGRadiusTemp = (double) gd.getNextNumber();
		boolean additionalBlurTemp = gd.getNextBoolean();
		double additionalBlurRadiusTemp = (double) gd.getNextNumber();
		String chosenAlgorithmsTemp = gd.getNextChoice();
		double customThrTemp = gd.getNextNumber();
		String chosenStackMethodsTemp = gd.getNextChoice();
		boolean separateTimestepsTemp = gd.getNextBoolean();
		boolean histogram16bitTemp = gd.getNextBoolean();
		nChannels = nChannels + Math.max(0, (int) gd.getNextNumber());	// New in V0.2.1: a negative number adds no channel (it crashed)
		
		chosenImageStyle = gd.getNextChoice();
		keepIntensities = chosenImageStyle.equals(intensityVariant [0]);	// New in V0.2.1: assigned both ways, since the default is true
		zeroStaysBackground = chosenImageStyle.equals(intensityVariant [2]);	// New in V0.2.1	
		
		// Introduced for init in Version V0.2.0
		initChannelArrays(nChannels);
		
		channelIDs [0] = channelIDTemp;
		includeDuplicateChannel [0] = includeDuplicateChannelTemp;
		medianFilter [0] = medianFilterTemp;
		medianRadius [0] = medianRadiusTemp;
		preBlur [0] = preBlurTemp;
		preBlurRadius [0] = preBlurRadiusTemp;
		subtractBackground [0] = subtractBackgroundTemp;
		subtractBGRadius [0] = subtractBGRadiusTemp;
		divideBackground [0] = divideBackgroundTemp;
		divideBGRadius [0] = divideBGRadiusTemp;
		additionalBlur [0] = additionalBlurTemp;
		additionalBlurRadius [0] = additionalBlurRadiusTemp;
		chosenAlgorithms [0] = chosenAlgorithmsTemp;
		customThr [0] = customThrTemp;
		chosenStackMethods [0] = chosenStackMethodsTemp;
		separateTimesteps [0] = separateTimestepsTemp;
		histogram16bit [0] = histogram16bitTemp;
	}
	System.gc();
	
	//read and process variables--------------------------------------------------
	if (gd.wasCanceled()) return false;
	if (gd.invalidNumber()) {
		// New in V0.2.1, see invalidNumberMessage
		IJ.error(PLUGIN_NAME, invalidNumberMessage(gd));
		return false;
	}
	
	for(int c = 1; c < nChannels; c++) {
		GenericDialog gd2 = new GenericDialog(PLUGIN_NAME + " on " + System.getProperty("os.name") + " - set parameters for channel " + (c+1));	
		//show Dialog-----------------------------------------------------------------
		//.setInsets(top, left, bottom)
		gd2.setInsets(0,0,0);	gd2.addMessage(PLUGIN_NAME + ", Version " + PLUGIN_VERSION + ", \u00a9 2019-2026 JN Hansen", SUPER_HEADING_FONT);
		gd2.setInsets(0,0,0);	gd2.addMessage("Select the preferences for channel to be segmented "+ (c+1) + " here.", INSTRUCTIONS_FONT);
		
		gd2.setInsets(0,10,0);	gd2.addNumericField("Channel Nr (>= 1 & <= nr of channels)", c+1, 0);
		gd2.setInsets(0,10,0);	gd2.addCheckbox("Include also an unsegmented copy of the channel", includeDuplicateChannel [0]);
		gd2.setInsets(0,10,0);	gd2.addCheckbox("1. Remove speckles with median filter - radius (px)", medianFilter [0]);
		gd2.setInsets(-23,100,0);	gd2.addNumericField("", medianRadius[0], 2);
		gd2.setInsets(0,10,0);	gd2.addCheckbox("2. Smooth with Gaussian blur - radius", preBlur [0]);
		gd2.setInsets(-23,100,0);	gd2.addNumericField("", preBlurRadius[0], 2);
		gd2.setInsets(0,10,0);	gd2.addCheckbox("3. Subtract Background before segmentation - radius", subtractBackground [0]);
		gd2.setInsets(-23,100,0);	gd2.addNumericField("", subtractBGRadius[0], 2);
		gd2.setInsets(0,10,0);	gd2.addCheckbox("4. Divide by Background before segmentation - radius", divideBackground [0]);
		gd2.setInsets(-23,100,0);	gd2.addNumericField("", divideBGRadius[0], 2);
		gd2.setInsets(0,10,0);	gd2.addCheckbox("5. Smooth with Gaussian blur - radius", additionalBlur [0]);
		gd2.setInsets(-23,100,0);	gd2.addNumericField("", additionalBlurRadius[0], 2);
		gd2.setInsets(0,10,0);	gd2.addChoice("6. Segmentation method", algorithm, chosenAlgorithms[0]);
		gd2.setInsets(0,0,0);	gd2.addMessage("Most methods open a second dialog for their own settings after"
				+ " pressing OK (exceptions: plain threshold algorithms & 'CUSTOM threshold').", INSTRUCTIONS_FONT);	
		gd2.setInsets(0,0,0);	gd2.addNumericField("If 'CUSTOM threshold' was selected, specify threshold here", customThr[0], 2);
		gd2.setInsets(0,0,0);	gd2.addChoice("Stack handling (not used by CANNY, PHANSALKAR, RIDGE, SPOT): ", stackMethod, chosenStackMethods[0]);	
		gd2.setInsets(0,0,0);	gd2.addCheckbox("Threshold every time step independently", separateTimesteps [0]);
		
		gd2.setInsets(5,0,0);
		gd2.addCheckbox("Automatic threshold from the full 16-bit histogram (advanced, automatic thresholds only)", histogram16bit [0]);
		gd2.setInsets(0,0,0);
		gd2.addMessage("(16-bit images, automatic methods only. Slow: Huang (about a minute per plane), Intermodes, Minimum)", INSTRUCTIONS_FONT);
		
		gd2.showDialog();

		//read and process variables--------------------------------------------------
		channelIDs [c] = (int) gd2.getNextNumber();
		includeDuplicateChannel [c] = gd2.getNextBoolean();
		medianFilter [c] = gd2.getNextBoolean();
		medianRadius [c] = (double) gd2.getNextNumber();
		preBlur [c] = gd2.getNextBoolean();
		preBlurRadius [c] = (double) gd2.getNextNumber();
		subtractBackground [c] = gd2.getNextBoolean();
		subtractBGRadius [c] = (double) gd2.getNextNumber();
		divideBackground [c] = gd2.getNextBoolean();
		divideBGRadius [c] = (double) gd2.getNextNumber();
		additionalBlur [c] = gd2.getNextBoolean();
		additionalBlurRadius [c] = (double) gd2.getNextNumber();
		chosenAlgorithms [c] = gd2.getNextChoice();
		customThr [c] = gd2.getNextNumber();
		chosenStackMethods [c] = gd2.getNextChoice();
		separateTimesteps [c] = gd2.getNextBoolean();
		histogram16bit [c] = gd2.getNextBoolean();		
		//read and process variables--------------------------------------------------
		if (gd2.wasCanceled()) return false;
		if (gd2.invalidNumber()) {
			// New in V0.2.1, see invalidNumberMessage
			IJ.error(PLUGIN_NAME, invalidNumberMessage(gd2));
			return false;
		}
	}	
	System.gc();
	return true;
}

/**
 * The message for a dialog in which a number field holds no number, or null if all its numbers are valid.
 * ImageJ reads such a field as NaN without a message (e.g. "5,5", with a comma), and NaN passes every check of the form
 * "value <= 0", so the run would go on with a setting switched off or meaningless. The settings dialogs refuse it.
 * 
 * New in V0.2.1: 
 */
public static String invalidNumberMessage(GenericDialog gd){
	if(!gd.invalidNumber())	return null;
	return gd.getErrorMessage() + " - invalid entry, possibly a typo or a comma as decimal separator."
			+ "\nPlease type numbers with a dot, e.g. 5.5, and start again.";
}

/** New V0.2.1: a setting that makes the run meaningless - the run will not start. <brief> is the line shown in the
 *	dialog, <detail> (may be null) the explanation that goes to the Log with it. */
private void refuse(String brief, String detail){
	checkErrors.add(brief);
	IJ.log(PLUGIN_NAME + " ERROR: " + brief + (detail == null ? "" : "\n" + detail));
}

/** Changed V0.2.1: a setting that is probably not intended - collected and shown with the others (showCheckResults)
 *	rather than as a pop-up of its own. <brief> is the line shown in the dialog, <detail> the explanation for the Log.
 *	Every image's report repeats <brief> as a WARNING (appendNotes). */
private void warn(String brief, String detail){
	checkWarnings.add(brief);
	IJ.log(PLUGIN_NAME + " WARNING: " + brief + (detail == null ? "" : "\n" + detail));
}

/**
 * New V0.2.1: shows what validateSettings collected, in ONE dialog per kind.
 * Errors: one dialog listing all of them, and the run does not start. Warnings: one dialog listing them, with
 * Continue and Cancel. Headless and macro runs show no dialog for warnings (they are in the Log); errors end there
 * with one message, because the run stops.
 * @return true if the run may start
 */
private boolean showCheckResults(){
	boolean dialog = showGUIs && !GraphicsEnvironment.isHeadless();
	if(!checkErrors.isEmpty()){
		String heading = checkErrors.size() == 1 ? "This setting must be changed before the run can start:"
				: "These " + checkErrors.size() + " settings must be changed before the run can start:";
		if(dialog){
			showCheckList("settings problem", heading, checkErrors, false);
		}else{
			IJ.error(PLUGIN_NAME, heading + "\n" + String.join("\n", checkErrors) + "\nDetails are in the Log.");
		}
		return false;
	}
	if(!checkWarnings.isEmpty() && dialog){
		String heading = checkWarnings.size() == 1 ? "Please check this setting:"
				: "Please check these " + checkWarnings.size() + " settings:";
		return showCheckList("warnings", heading, checkWarnings, true);
	}
	return true;
}

/**
 * New V0.2.1: the dialog of showCheckResults. The problems are short lines in a text field WITH A SCROLL BAR, so a long
 * list cannot make the dialog taller than the screen (one addMessage per problem would); the explanations are in the
 * Log, so the dialog stays short.
 * @return true for Continue
 */
private boolean showCheckList(String title, String heading, java.util.ArrayList<String> items, boolean canContinue){
	String text = "";
	for(int i = 0; i < items.size(); i++){
		text += "- " + items.get(i) + "\n";
	}
	java.awt.TextArea list = new java.awt.TextArea(text, Math.min(12, items.size() + 1), 90,
			java.awt.TextArea.SCROLLBARS_VERTICAL_ONLY);	// no horizontal bar: long lines wrap
	list.setEditable(false);
	java.awt.Panel panel = new java.awt.Panel();
	panel.add(list);

	GenericDialog gd = new GenericDialog(PLUGIN_NAME + " - " + title);
	gd.setInsets(0,0,0);	gd.addMessage(heading, SUB_HEADING_FONT);
	gd.addPanel(panel);
	gd.setInsets(5,0,0);	gd.addMessage("The explanations are in the Log window.", INSTRUCTIONS_FONT);
	if(canContinue){
		gd.setOKLabel("Continue");
	}else{
		gd.hideCancelButton();
	}
	gd.showDialog();
	return canContinue && !gd.wasCanceled();
}

/**
 * Check the settings once, whatever route they arrived by. Returns false only for
 * problems that would make the run meaningless; everything else warns and continues.
 * Changed V0.2.1: every check runs and reports through refuse / warn; showCheckResults shows them all at the end.
 */
private boolean validateSettings(){
	checkErrors.clear();
	checkWarnings.clear();
	if(channelIDs == null || channelIDs.length == 0){
		refuse("No channel was configured.", null);
		return showCheckResults();
	}

	for(int c = 0; c < channelIDs.length; c++){
		if(channelIDs [c] < 1){
			refuse("Channel number " + channelIDs [c] + " is not valid (it must be 1 or higher).", null);
		}
		// The same channel twice means the second pass segments an already-segmented
		// channel, which silently produces nonsense.
		for(int d = 0; d < c; d++){
			if(channelIDs [c] == channelIDs [d]){
				refuse("Channel " + channelIDs [c] + " is configured twice.",
						"The second run would segment the output of the first."
						+ " Insert different channel IDs for different channels.");
				break;	// one line per repeated channel, however often it repeats
			}
		}

		// Radii and sigmas. Written as !(x > 0), so that NaN (no number) is refused too.
		if(medianFilter [c] && !(medianRadius [c] > 0)){
			refuse("Channel " + channelIDs [c] + ": the median filter radius must be > 0.", null);
		}
		if(preBlur [c] && !(preBlurRadius [c] > 0)){
			refuse("Channel " + channelIDs [c] + ": the pre-segmentation blur radius must be > 0.", null);
		}
		if(subtractBackground [c] && !(subtractBGRadius [c] > 0)){
			refuse("Channel " + channelIDs [c] + ": the rolling-ball radius must be > 0.", null);
		}
		if(divideBackground [c] && !(divideBGRadius [c] > 0)){
			refuse("Channel " + channelIDs [c] + ": the divide-by-background radius must be > 0.", null);
		}
		if(additionalBlur [c] && !(additionalBlurRadius [c] > 0)){
			refuse("Channel " + channelIDs [c] + ": the Gaussian blur radius must be > 0.", null);
		}

		/*	Alerting about consequences from divide-by-background computing value / blurredValue in 32-bit.
 		 * 	Where the blurred background is ~0 the result is Inf or NaN, which can impact results (see warning).
		 */
		if(divideBackground [c] && RIDGE_DETECTION.equals(chosenAlgorithms [c]) && ridgeSettings [c] != null && !ridgeSettings [c].darkLine){
			warn("Channel " + channelIDs [c] + ": with 'Divide by Background', no lines are found where the background is (close to) zero.",
				"It divides by a blurred copy of the image. Where the background of this channel is (close to) zero"
				+ "\n(e.g., in a channel that was already background-subtracted) the result is infinite or"
				+ "\nundefined. Ridge detection reads such voxels as 0, i.e. as background, so it finds no lines there."
				+ "\nPrefer 'Subtract Background' over 'Divide by Background' for such images.");
		}else if(divideBackground [c]){
			warn("Channel " + channelIDs [c] + ": 'Divide by Background' fills the mask where the background is (close to) zero.",
				"It divides by a blurred copy of the image. Where the background of this channel is (close to) zero "
				+ "\n(e.g., in a channel that was already background-subtracted) the result is infinite or"
				+ "\nundefined, and infinite voxels pass every threshold, so the background becomes foreground there."
				+ "\nPrefer 'Subtract Background' over 'Divide by Background' for such images."
				+ divideNote(c));
		}

		// Two blurs in a row is legal but rarely intended.
		if(preBlur [c] && additionalBlur [c]){
			warn("Channel " + channelIDs [c] + ": the image is blurred twice (before and after the background removal).",
				"Both the pre-background blur (" + df3.format(preBlurRadius [c])
				+ ")\nand the post-background blur (" + df3.format(additionalBlurRadius [c])
				+ ")\nare enabled. The image is smoothed twice; the effective smoothing is"
				+ "\nlarger than either value. This is only useful if you deliberately want to"
				+ "\nsmooth before AND after background removal.");
		}

		// A blur wider than the structures removes them.
		if(preBlur [c] && subtractBackground [c] && preBlurRadius [c] >= subtractBGRadius [c]){
			warn("Channel " + channelIDs [c] + ": the pre-blur radius is not smaller than the rolling-ball radius.",
				"The pre-blur radius (" + df3.format(preBlurRadius [c])
				+ ") is not smaller than the rolling-ball radius (" + df3.format(subtractBGRadius [c])
				+ "). Smoothing at the scale of the background estimate largely cancels the"
				+ " background subtraction. A pre-blur of about a quarter of the rolling-ball"
				+ " radius is a reasonable starting point.");
		}

		if(chosenAlgorithms [c].equals("CUSTOM threshold") && Double.isNaN(customThr [c])){
			// New in V0.2.1
			refuse("Channel " + channelIDs [c] + ": the CUSTOM threshold is not a number.", null);
		}
		
		if(chosenAlgorithms [c].equals("HYSTERESIS threshold")){
			// New in V0.2.1
			if(chosenLowAlg [c].equals(hystAlgorithms [0]) && Double.isNaN(customLowThr [c]))
				refuse("Channel " + channelIDs [c] + ": the hysteresis low threshold is not a number.", null);
			if(chosenHighAlg [c].equals(hystAlgorithms [0]) && Double.isNaN(customHighThr [c]))
				refuse("Channel " + channelIDs [c] + ": the hysteresis high threshold is not a number.", null);
		}

		/*	CUSTOM threshold with the default value is almost always an oversight. Changed V0.2.1: the text said every
		 *	voxel ABOVE zero is kept; a voxel is removed only if value < threshold, so at 0 every voxel stays, and in
		 *	a binary output the background becomes foreground too. */
		if(chosenAlgorithms [c].equals("CUSTOM threshold") && customThr [c] == 0.0){
			warn("Channel " + channelIDs [c] + ": the CUSTOM threshold is 0, so no voxel is removed.",
					"Segmentation method is 'CUSTOM threshold' but the threshold is 0. A voxel is removed only if it is"
							+ "\nbelow the threshold, so every voxel stays" 
							+ (zeroStaysBackground ? " (with this style, voxels of 0 after preprocessing stay background)."
									: " - in a binary output the background becomes foreground too.")
							+ "\nDid you mean to enter a threshold value?");
		}
		
		/*	The same for the custom values of expansion from seeds: the object extent keeps the voxels at or above its value
		 *	(dark-line ridge seeds: at or below), and the high intensity cores the voxels at or above theirs. */
		if(chosenAlgorithms [c].equals(EXPANSION_SEEDS) && expansionSettings [c] != null){
			ciliaQ_Prep_jnh.expansion.ExpansionSettings es = expansionSettings [c];
			boolean darkSeeds = ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_RIDGE.equals(es.seedSource) && es.ridge.darkLine;
			if(es.customValueForLowThreshold() && es.customLowThr == 0.0){
				warn("Channel " + channelIDs [c] + ": the custom value for the object extent is 0, so the extent holds "
						+ (darkSeeds ? "only voxels of 0 or below." : "every voxel."),
					"Expansion from seeds keeps a voxel in the object extent if it is "
					+ (darkSeeds ? "at or below this value (dark-line ridge seeds), so at 0 only voxels of 0 or below stay."
						: "at or above this value, so at 0 every voxel stays" + (zeroStaysBackground
							? " (with this style, voxels of 0 after preprocessing stay background)."
							: " and the objects grow into the background."))
					+ "\nDid you mean to enter a value?");
			}
			if(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_HIGH.equals(es.seedSource) && es.customValueForSeedThreshold() && es.customSeedThr == 0.0){
				warn("Channel " + channelIDs [c] + ": the custom seed threshold is 0, so every voxel of the extent is a seed core.",
					"High intensity cores keep the voxels at or above this value, so at 0 each object of the extent is one"
					+ "\nseed, and no object is split.\nDid you mean to enter a value?");
			}
		}

		// Hysteresis with the low threshold stricter than the high one cannot grow.
		if(chosenAlgorithms [c].equals("HYSTERESIS threshold")
				&& chosenLowAlg [c].equals(chosenHighAlg [c])
				&& !chosenLowAlg [c].equals(hystAlgorithms[0])){
			warn("Channel " + channelIDs [c] + ": hysteresis low and high threshold use the same method, so it acts as a plain threshold.",
				"Hysteresis thresholding was selected but the"
				+ "\nlow and high thresholds use the same method (" + chosenLowAlg [c] + "),"
				+ "\nso it behaves like a plain threshold. Pick a more inclusive method for the"
				+ "\nlow threshold, for example Triangle low and Otsu high.");
		}

		/*	The 3D suite is needed for two methods. Changed V0.2.1: the line says how to install it, since the settings
		 *	dialogs of the two methods no longer carry an installation note. */
		if(chosenAlgorithms [c].equals("CANNY 3D") || chosenAlgorithms [c].equals("HYSTERESIS threshold")){
			try{
				Class.forName("mcib3d.image3d.ImageInt");
			}catch(ClassNotFoundException e){
				refuse("Channel " + channelIDs [c] + ": '" + chosenAlgorithms [c] + "' requires the 3D ImageJ Suite, which is not"
					+ " installed. Install it with Help > Update... > Manage update sites > '3D ImageJ Suite' and restart Fiji.",
					"See https://github.com/hansenjn/CiliaQ/wiki/Installing-CiliaQ");
			}
		}
		
		// New V0.2.1: impossible detector settings stop the run before any image is opened
		String reject = null;
		if(chosenAlgorithms [c].equals(RIDGE_DETECTION) && ridgeSettings [c] != null){
			reject = ridgeSettings [c].settingsRejectionReason();
		}else if(chosenAlgorithms [c].equals(SPOT_DETECTION) && spotSettings [c] != null){
			reject = spotSettings [c].rejectionReason();
		}else if(chosenAlgorithms [c].equals(EXPANSION_SEEDS) && expansionSettings [c] != null){
			String src = expansionSettings [c].seedSource;
			reject = expansionSettings [c].rejectionReason();
			String seedReject = null;
			if(src.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_SPOT))
				seedReject = expansionSettings [c].toSpotSettings().rejectionReason();
			else if(src.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_RIDGE))
				seedReject = expansionSettings [c].toRidgeSettings().settingsRejectionReason();
			if(reject == null && seedReject != null){
				// named as the seeds, since the user chose expansion, not ridge or spot detection
				reject = "expansion from seeds, " + (src.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_SPOT) ? "spot" : "ridge")
						+ " seeds: " + seedReject.replaceFirst("^(spot|ridge) detection: ", "");
			}
		}else if(chosenAlgorithms [c].equals("CANNY 3D") && cannySettings [c] != null){
			reject = cannySettings [c].rejectionReason();
		}else if(ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(chosenAlgorithms [c]) && phansalkarSettings [c] != null){
			reject = phansalkarSettings [c].rejectionReason();
		}else if(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(chosenAlgorithms [c]) && fractionSettings [c] != null){
			reject = fractionSettings [c].rejectionReason(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL.equals(chosenAlgorithms [c]));
		}
		if(reject != null){
			refuse("Channel " + channelIDs [c] + ": " + reject + ".", null);
		}
	}

	if(chosenImageStyle.equals(intensityVariant[1]) || chosenImageStyle.equals(intensityVariant[2])){
		warn("Binary output: Fine for measuring intensity values in non-segmented channels,\nbut intensity values that CiliaQ derives from the segmented channels will be meaningless.",
			"Segmentation style is set to produce a BINARY image. CiliaQ can still reconstruct"
			+ "\ncilia from it and this option can be helpful if you have 0 background pixel values."
			+ "\nHowever, note that intensity values derived from the mask / reconstruction channel"
			+ "\nwill be meaningless. Intensity measures on all other channels will be fine."
			+ "\nUse 'Keep intensities above threshold' unless you specifically"
			+ " need a binary mask.");
	}
	return showCheckResults();
}

/**
 * For the Divide by Background warning (validateSettings), we notify about what voxels that are not a number
 * or infinite mean for the method and the segmentation style of channel c:
 * 	- FRACTION, PHANSALKAR, spot detection (also as spot seeds), Canny 3D and ridge detection of dark lines (also as ridge
 * 	  seeds) cannot work with them, so an image that has them is not processed (nonFiniteMessage);
 * 	- For the other methods, no warning is required: voxels that are not a number pass no threshold (segmentImage) and 
 *    infinite voxels pass every threshold.
 * 	- Ridge detection of bright lines has a warning of its own, without this note (validateSettings).
 */
private String divideNote(int c){
	String alg = chosenAlgorithms [c];
	boolean darkRidge = (RIDGE_DETECTION.equals(alg) && ridgeSettings [c] != null && ridgeSettings [c].darkLine)
			|| (EXPANSION_SEEDS.equals(alg) && expansionSettings [c] != null && expansionSettings [c].ridge.darkLine
			&& ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_RIDGE.equals(expansionSettings [c].seedSource));
	boolean spotSeeds = EXPANSION_SEEDS.equals(alg) && expansionSettings [c] != null
			&& ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_SPOT.equals(expansionSettings [c].seedSource);
	if(darkRidge || spotSeeds || ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(alg)
			|| ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(alg)
			|| SPOT_DETECTION.equals(alg) || "CANNY 3D".equals(alg)){
		return "\n" + (darkRidge ? "Ridge detection of dark lines" : spotSeeds ? "Expansion with spot seeds" : alg)
				+ " cannot work with such voxels: an image that has"
				+ " them is not processed. Try other preprocessing, e.g. Subtract Background.";
	}
	return "";
}

/** Checks that need the image. Returns false to skip this image, not to abort the batch. */
private boolean validateAgainstImage(ImagePlus imp, int task){
	boolean ok = true;
	for(int c = 0; c < channelIDs.length; c++){
		if(channelIDs [c] > imp.getNChannels()){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": settings ask for channel "
				+ channelIDs [c] + " but the image has only " + imp.getNChannels()
				+ " channel(s). Skipping this image.", ProgressReporter.ERROR);
			ok = false;
		}
	}
	/*	Expansion from seeds and the FRACTION methods hold a whole volume in one Java array, which takes at most
	 *	MAX_ARRAY_LENGTH values. An image too large for that is refused here, with what to do instead. */
	for(int c = 0; c < channelIDs.length; c++){
		String tooLarge = tooLargeForOneArray(imp, c);
		if(tooLarge != null){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": " + tooLarge
				+ " Skipping this image.", ProgressReporter.ERROR);
			ok = false;
		}
	}
	// Warn about stack handling mismatches.
	for(int c = 0; c < channelIDs.length; c++){
		if(chosenAlgorithms [c].equals("CANNY 3D")) continue;
		
		/*	The stack-handling notes only for the methods that read the stack-handling choice: a custom
		 *	threshold, PHANSALKAR (always per slice), RIDGE and SPOT detection (always the whole stack) ignore it. */
		boolean usesStackChoice = !(chosenAlgorithms [c].equals("CUSTOM threshold") || chosenAlgorithms [c].equals(RIDGE_DETECTION)
				|| chosenAlgorithms [c].equals(SPOT_DETECTION) || ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(chosenAlgorithms [c]));
		
		if(usesStackChoice && imp.getNSlices() > 1 && chosenStackMethods [c].equals(STACK_NO_STACK)){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c]
				+ ": stack handling is set to '"
				+ STACK_NO_STACK + "' but the image has " + imp.getNSlices()
				+ " slices. " + (ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(chosenAlgorithms [c])
					? "The FRACTION thresholds will be taken from the whole stack."
					: "The threshold will be taken from the first slice only."),
				ProgressReporter.NOTIFICATION);
		}else if(imp.getNSlices() > 1 && chosenStackMethods [c].equals(STACK_PER_SLICE)
				&& (chosenAlgorithms [c].equals("HYSTERESIS threshold")
						|| chosenAlgorithms [c].equals(EXPANSION_SEEDS)) && hasAutoThreshold(c)){
			/*	A per-slice threshold cannot apply to these two. Both grow objects THROUGH z -
			 *	hysteresis via the 3D Hysteresis Thresholding plugin, expansion via 26-connected
			 *	growth - so they need one threshold pair for the whole stack. A different threshold
			 *	per slice would cut objects at slice boundaries. Say so rather than pool silently. */
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
				+ ": stack handling '" + STACK_PER_SLICE
				+ "' cannot be used with '" + chosenAlgorithms [c] + "', which needs one threshold"
				+ " for the whole stack because it connects objects across slices."
				+ " The pooled-histogram threshold is used for this channel instead.",
				ProgressReporter.NOTIFICATION);
		}else if(usesStackChoice && imp.getNSlices() == 1 && (imp.getNFrames() == 1 || separateTimesteps [c])
				&& !chosenStackMethods [c].equals(STACK_NO_STACK)){
			/*	The other choices threshold the slice itself, as ImageJ's Threshold dialog does. The stack histogram
			 *	(getHistogramThreshold) has bins of its own, so its automatic thresholds can lie a few bins away. Hysteresis and
			 *	expansion use it for per slice too (stackMethodForStackWideMethod). */
			boolean stackHistogram = hasAutoThreshold(c) && (chosenStackMethods [c].equals(STACK_POOLED)
					|| (chosenStackMethods [c].equals(STACK_PER_SLICE) && (chosenAlgorithms [c].equals("HYSTERESIS threshold")
						|| chosenAlgorithms [c].equals(EXPANSION_SEEDS))));
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
					+ (stackHistogram ? ": the image is a single slice. With stack handling method '" + chosenStackMethods [c] + "', automatic"
							+ " thresholds are computed differently than with the other stack handling methods, also on a single slice,"
							+ " and can lie a few histogram bins away."
				: ": the image is a single slice, so stack handling '" + chosenStackMethods [c] + "' has no effect."),
				ProgressReporter.NOTIFICATION);
		}
		
		/*	"No stack" with time steps thresholded together takes the threshold from the first
		 *	slice of the first time step and applies it to every time step. */
		if(usesStackChoice && imp.getNFrames() > 1 && !separateTimesteps [c] && chosenStackMethods [c].equals(STACK_NO_STACK)
				&& !ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(chosenAlgorithms [c])){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] + ": stack handling is '" + STACK_NO_STACK
				+ "' and the time steps are"
				+ " thresholded together, so the threshold is taken from the first slice of the first time step and applied to"
				+ " every time step. '" + STACK_POOLED + "' and the maximum-intensity projection pool all time steps.",
				ProgressReporter.NOTIFICATION);
		}
		
		if(separateTimesteps [c] && imp.getNFrames() == 1){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
				+ ": 'threshold every time step"
				+ " independently' is on but the image has a single frame.",
				ProgressReporter.NOTIFICATION);
		}
	}
	if(imp.getBitDepth() == 8){
		for(int c = 0; c < channelIDs.length; c++){
			if(divideBackground [c]){
				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c] 
					+ ": the image is 8-bit and divide-by-background produces 32-bit ratios; the dynamic range"
					+ " available for thresholding is very small.", ProgressReporter.NOTIFICATION);
			}
		}
	}
	return ok;
}

/**	The most values one Java array takes: 2^31 - 1, less the few that some Java VMs keep for the array's header. */
static final int MAX_ARRAY_LENGTH = Integer.MAX_VALUE - 8;

/**
 * Expansion from seeds holds one time step of the channel in one Java array. The FRACTION methods hold the values they
 * take their thresholds from: all slices, or one slice with a separate threshold per slice, of every time step unless
 * each time step is thresholded independently. A maximum-intensity projection is one plane, which always fits.
 *
 * @param imp	the image
 * @param c		the channel's index in channelIDs
 * @return why the channel is too large for its method and what to do instead, or null if it fits
 * 
 * New in v0.2.1
 */
private String tooLargeForOneArray(ImagePlus imp, int c){
	boolean expansion = EXPANSION_SEEDS.equals(chosenAlgorithms [c]);
	boolean fraction = ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(chosenAlgorithms [c])
			&& !chosenStackMethods [c].equals(STACK_MIP);
	
	if(!expansion && !fraction) {
		return null;
	}

	long plane = (long) imp.getWidth() * imp.getHeight();
	long slices = expansion || !chosenStackMethods [c].equals(STACK_PER_SLICE) ? imp.getNSlices() : 1;
	long frames = expansion || separateTimesteps [c] ? 1 : imp.getNFrames();
	
	if(plane * slices * frames <= MAX_ARRAY_LENGTH) {
		return null;
	}

	String size = imp.getWidth() + " x " + imp.getHeight() + (slices > 1 ? " x " + slices + " slices" : "")
			+ (frames > 1 ? " x " + frames + " time steps" : "") + " = " + String.format(Locale.US, "%,d", plane * slices * frames)
			+ " voxels";
	String tiles = "cut the image into tiles in x and y (e.g. with Image > Duplicate... of a rectangle) and process each tile.";
	if(expansion){
		return chosenAlgorithms [c] + " holds one time step in one Java array, which takes at most about 2.1 billion values,"
				+ " and one time step of this image has " + size + ". To process it, " + tiles
				+ " Let the tiles overlap by more than the largest object, so that every object is whole in one tile.";
	}
	String fits = "the stack handling '" + STACK_MIP + "'";
	if(!chosenStackMethods [c].equals(STACK_PER_SLICE) && plane * frames <= MAX_ARRAY_LENGTH)
		fits += " or '" + STACK_PER_SLICE + "'";
	if(frames > 1 && plane * slices <= MAX_ARRAY_LENGTH)
		fits += ", or thresholding every time step independently";
	return chosenAlgorithms [c] + " takes its thresholds from " + size + " in one Java array, which takes at most about"
			+ " 2.1 billion values. What fits: " + fits + ". Or " + tiles;
}


/**	The ridge settings from macro options; key = "c<n>-ridge-" for RIDGE DETECTION, "c<n>-exp-ridge-" for
 * 	the seed tool's ridge seeds. */
private void readRidgeMacro(String options, String key, ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs){
	/*
	 * The simple keys are always read. The ADVANCED keys are honoured only when
	 * actually present: only if all three are given is advancedOverride set, so
	 * deriveFromRange() will not recompute over the top of it. Without that, a macro
	 * could not pin sigma/thresholds at all.
	*/
	rs.lineWidth = macroDouble(options, key + "width", rs.lineWidth);
	rs.sensitivity = macroDouble(options, key + "sensitivity", rs.sensitivity);
	rs.minLength = macroDouble(options, key + "min-length", rs.minLength);
	rs.maxLength = macroDouble(options, key + "max-length", rs.maxLength);
	
	/*
	 * macroFlag, NOT macroValue. macroValue looks for "key=" and so returns null
	 * for a BARE flag, which would make "macroValue(...) == null" always true.
	 */
	rs.resolveCrossings = !macroFlag(options, key + "no-crossings");
	rs.darkLine = macroFlag(options, key + "dark");
	
	/*
	 * Negative flags, because these three default to TRUE - same convention as
	 * ridge-no-crossings. Without them a GUI user could switch a detector option
	 * off and the recorded macro could not reproduce it.
	 */
	rs.correctPosition = !macroFlag(options, key + "no-correct-position");
	rs.estimateWidth = !macroFlag(options, key + "no-estimate-width");
	rs.extendLine = !macroFlag(options, key + "no-extend-line");
	
	/*
	 * Z method and clean-up rules. Flags for the switches (negative
	 * ones for those that default to on, as above), values for the numbers. ridge-z
	 * takes a token: classic, in-focus or 3D.
	 */
	String zTok = macroValue(options, key + "z");
	if (zTok != null) {
		String zm = ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.zMethodFromToken(zTok);
		if (zm != null)
			rs.zMethod = zm;
		else
			addMacroWarning("unknown value for '" + key + "z': '" + zTok + "' (classic, in-focus or 3D) - keeping "
				+ rs.zMethodToken());
	}
	rs.copyRule = macroFlag(options, key + "copy-rule");
	rs.copyRatio = macroDouble(options, key + "copy-ratio", rs.copyRatio);
	rs.copyReach = macroDouble(options, key + "copy-reach", rs.copyReach);
	rs.kinkRule = macroFlag(options, key + "kink-rule");
	rs.kinkAngle = macroDouble(options, key + "kink-angle", rs.kinkAngle);
	rs.branchRule = macroFlag(options, key + "branch-rule");
	rs.trimForks = macroDouble(options, key + "trim-forks", rs.trimForks);
	String spTok = macroValue(options, key + "short-pieces"); // join, drop or apart

	if (spTok != null) {
		String sp = ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.shortPiecesFromToken(spTok);
		if (sp != null)
			rs.shortPieces = sp;
		else
			addMacroWarning("unknown value for '" + key + "short-pieces': '" + spTok
					+ "' (join, drop or apart), keeping " + rs.shortPiecesToken());
	}
	rs.crossingRule = macroFlag(options, key + "crossing-rule");
	rs.parallelRule = macroFlag(options, key + "parallel-rule");
	rs.turnRelease = !macroFlag(options, key + "no-turn-release");
	rs.zProfileSmoothing = macroDouble(options, key + "z-smoothing",
			rs.zProfileSmoothing);
	rs.turnAngle = macroDouble(options, key + "turn-angle", rs.turnAngle);
	rs.turnTangent = macroDouble(options, key + "turn-tangent", rs.turnTangent);
	rs.turnContinuity = macroDouble(options, key + "turn-continuity",
			rs.turnContinuity);
	
	boolean hasSigma = macroValue(options, key + "sigma") != null;
	boolean hasUpper = macroValue(options, key + "upper") != null;
	boolean hasLower = macroValue(options, key + "lower") != null;
	if (hasSigma && hasUpper && hasLower) {
		rs.sigma = macroDouble(options, key + "sigma",
				ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.sigmaForWidth(rs.lineWidth));
		rs.upperThreshold = macroDouble(options, key + "upper", rs.upperThreshold);
		rs.lowerThreshold = macroDouble(options, key + "lower", rs.lowerThreshold);
		rs.advancedOverride = true;
	} else if (hasSigma || hasUpper || hasLower) {
		addMacroWarning("'" + key + "sigma', '" + key + "upper' and '" + key + "lower' must be given"
				+ " together - the partial set was ignored and all three are derived from the image");
	}
}

/**
 * Sets all settings from a macro option string, as written by the macro recorder (createRecordString) or by hand.
 * 
 * The keys are read in two parts:
 * 	- first the keys for the whole run: process, keep-awake, output and number-format;
 * 	- then the per-channel settings, either from a settings file (settings=[path], route A) or from the option string
 * 	  itself (route B).
 * 
 * With settings=[path], the file supplies every per-channel setting. Any other key in the string is named in a macro
 * warning, and so is number-format if the file has a "Number format:" line, which overrides it.
 * 
 * In route B, a missing key keeps its default, with one exception. A channel without c<n>-duplicate or
 * c<n>-no-duplicate gets no unsegmented copy, plus a warning, since macros written before v0.2.1 rely on that channel
 * layout.
 * 
 * Choices match exactly first, then as a unique abbreviation, then the same two ignoring case. Flags are also read as
 * key=true and key=false. An unknown choice or flag value is reported as a macro warning and read as its default.
 * 
 * Since every option string is logged and every value that cannot be read is reported, the log and the report show what
 * a hand-written or LLM-written macro actually ran. For example, a misspelled "c1-method=[Otzu]" shows up as a warning,
 * not only as an unexpected image. A misspelled key (e.g. "c1-mehtod=[Otsu]") is not recognised as a key and gets no
 * warning; its setting keeps the default, and only the logged option string shows it.
 * 
 * Mirrors CiliaQMain.readSettingsFromMacroString.
 *
 * @param options	the macro option string (Macro.getOptions())
 * @return false if the settings could not be established: fewer than 1 channel, or a settings file that could not be
 * 			imported
 */
private boolean readSettingsFromMacroString(String options){
	IJ.log(PLUGIN_NAME + " " + PLUGIN_VERSION + ": reading settings from macro options.");
	IJ.log("  options: " + options);

	/*	New in V0.2.1: the task comes from "process="; v0.2.0 always processed the front image, so "all images open in
	 *	FIJI" ran on one image without a message. The multi-file mode needs its file dialog, so a macro falls back to the
	 *	active image, with a warning. */
	selectedTaskVariant = macroChoice(options, "process", taskVariant, taskVariant[0]);
	if(selectedTaskVariant.equals(taskVariant[1])){
		addMacroWarning("process=[" + taskVariant[1] + "] needs the file dialog and cannot run from a macro - the active image is processed");
		selectedTaskVariant = taskVariant[0];
	}
	showGUIs = false;
	keepAwake = macroFlag(options, "keep-awake");

	chosenOutputName = macroChoice(options, "output", outputVariant, outputVariant[0]);
	ChosenNumberFormat = macroChoice(options, "number-format", nrFormats, nrFormats[0]);
	if(ChosenNumberFormat.equals(nrFormats[0])){
		df6.setDecimalFormatSymbols(reportSymbols(Locale.US));
		df3.setDecimalFormatSymbols(reportSymbols(Locale.US));
		df0.setDecimalFormatSymbols(reportSymbols(Locale.US));
	}else{
		df6.setDecimalFormatSymbols(reportSymbols(Locale.GERMANY));
		df3.setDecimalFormatSymbols(reportSymbols(Locale.GERMANY));
		df0.setDecimalFormatSymbols(reportSymbols(Locale.GERMANY));
	}

	// Route A: a settings file supplies every per-channel setting;
	// the other keys are named in a warning (warnKeysIgnoredBySettingsFile).
	if(macroValue(options, "settings") != null){
		
		// New in V0.2.1: when the file supplies the settings; name the keys it overrides
		warnKeysIgnoredBySettingsFile(options);
		
		selectedSettingsVariant = settingsMethod[1];
		return importSettings();
	}

	// Route B: per-channel settings come from the option string itself.
	selectedSettingsVariant = settingsMethod[0];
	
	/*	New in V0.2.1: every text that named the old binary style before (it occurs in that style's name, ignoring case,
	 *	but not in the keep-intensities style's) keeps meaning it, although it may now occur in the third style's name
	 *	too ("binary", "max", "creates a binary image"); the third style needs its own words ("unless 0") or its name. */
	String styleValue = macroValue(options, "segmentation-style");
	String styleText = styleValue == null ? null : styleValue.replace("[", "").replace("]", "").trim().toLowerCase(Locale.ROOT);
	if(styleText != null && !styleText.isEmpty() && !intensityVariant[2].toLowerCase(Locale.ROOT).equals(styleText)
			&& intensityVariant[1].toLowerCase(Locale.ROOT).contains(styleText)
			&& !intensityVariant[0].toLowerCase(Locale.ROOT).contains(styleText)){
		chosenImageStyle = intensityVariant[1];	// the old binary style
	}else{
		chosenImageStyle = macroChoice(options, "segmentation-style", intensityVariant, intensityVariant[0]);
	}
	
	keepIntensities = chosenImageStyle.equals(intensityVariant[0]);
	zeroStaysBackground = chosenImageStyle.equals(intensityVariant[2]);


	nChannels = macroInt(options, "channels", 1);
	if(nChannels < 1){
		IJ.error(PLUGIN_NAME + ": channels=" + nChannels + " is not valid.");
		return false;
	}
	initChannelArrays(nChannels);

	for(int c = 0; c < nChannels; c++){
		String p = "c" + (c+1) + "-";
		channelIDs [c] = macroInt(options, p + "nr", c+1);
		
		/*	New in V0.2.1: explicit in both directions. "c<n>-duplicate" (or =true) on, "c<n>-no-duplicate" (or c<n>-duplicate=false)
		 *	off. A macro with neither was written before both existed: no copy, as it was written for (adding it would shift
		 *	the output channels a later CiliaQ macro relies on), with a notification. Settings files unchanged. */
		String padded = " " + options + " ";
		// "c<n>-no-duplicate=false" means "not without the copy", so it counts as on
		boolean dupOn = macroFlag(options, p + "duplicate") || macroFlagFalse(options, p + "no-duplicate");
		boolean dupOff = macroFlag(options, p + "no-duplicate") || macroFlagFalse(options, p + "duplicate");
		// either key written at all (as a flag or with a value; a value not understood is reported by macroFlag)
		boolean dupKeyGiven = padded.contains(" " + p + "duplicate ") || padded.contains(" " + p + "no-duplicate ")
				|| flagValue(padded, p + "duplicate") != null || flagValue(padded, p + "no-duplicate") != null;
		if(dupOn && dupOff){
			addMacroWarning("'" + p + "duplicate' and '" + p + "no-duplicate' contradict each other - no unsegmented copy");
		}else if(!dupKeyGiven){
			addMacroWarning("neither '" + p + "duplicate' nor '" + p + "no-duplicate' given - no unsegmented copy, as in"
					+ " macros written before v0.2.1 (the dialog includes it by default); add one of the two to choose");
		}
		includeDuplicateChannel [c] = dupOn && !dupOff;

		medianFilter [c] = macroValue(options, p + "median") != null;
		if(medianFilter [c]) medianRadius [c] = macroDouble(options, p + "median", medianRadius [c]);
		
		preBlur [c] = macroValue(options, p + "preblur") != null;
		if(preBlur [c]) preBlurRadius [c] = macroDouble(options, p + "preblur", preBlurRadius [c]);

		subtractBackground [c] = macroValue(options, p + "subtract-bg") != null;
		if(subtractBackground [c]) subtractBGRadius [c] = macroDouble(options, p + "subtract-bg", subtractBGRadius [c]);

		divideBackground [c] = macroValue(options, p + "divide-bg") != null;
		if(divideBackground [c]) divideBGRadius [c] = macroDouble(options, p + "divide-bg", divideBGRadius [c]);

		additionalBlur [c] = macroValue(options, p + "blur") != null;
		if(additionalBlur [c]) additionalBlurRadius [c] = macroDouble(options, p + "blur", additionalBlurRadius [c]);

		chosenAlgorithms [c] = macroChoice(options, p + "method", algorithm, chosenAlgorithms [c]);
		customThr [c] = macroDouble(options, p + "custom-thr", customThr [c]);
		chosenStackMethods [c] = macroChoice(options, p + "stack", stackMethod, chosenStackMethods [c]);
		separateTimesteps [c] = macroFlag(options, p + "separate-timesteps");
		histogram16bit [c] = macroFlag(options, p + "16-bit-histogram");

		if(chosenAlgorithms [c].equals("HYSTERESIS threshold")){
			chosenLowAlg [c] = macroChoice(options, p + "hyst-low", hystAlgorithms, chosenLowAlg [c]);
			chosenHighAlg [c] = macroChoice(options, p + "hyst-high", hystAlgorithms, chosenHighAlg [c]);
			customLowThr [c] = macroDouble(options, p + "hyst-low-thr", customLowThr [c]);
			customHighThr [c] = macroDouble(options, p + "hyst-high-thr", customHighThr [c]);
		}else if(chosenAlgorithms [c].equals(RIDGE_DETECTION)){
			ridgeSettings[c] = ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.initDefault();
			readRidgeMacro(options, p + "ridge-", ridgeSettings[c]);	// Shared with the seed tool (exp-ridge-)
		}else if(ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(chosenAlgorithms [c])){
			phansalkarSettings [c] = ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.initDefault();
			phansalkarSettings [c].radius = macroDouble(options, p + "phansalkar-radius", phansalkarSettings [c].radius);
			phansalkarSettings [c].k = macroDouble(options, p + "phansalkar-k", phansalkarSettings [c].k);
			phansalkarSettings [c].r = macroDouble(options, p + "phansalkar-r", phansalkarSettings [c].r);
			phansalkarSettings [c].p = macroDouble(options, p + "phansalkar-p", phansalkarSettings [c].p);
			phansalkarSettings [c].q = macroDouble(options, p + "phansalkar-q", phansalkarSettings [c].q);
		}else if(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(
				chosenAlgorithms [c])){
			/* Both variants read the same keys; the unused ones simply keep their defaults. */
			fractionSettings [c] = ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.initDefault();
			fractionSettings [c].fGlobal = macroDouble(options, p + "fraction-f", fractionSettings [c].fGlobal);
			fractionSettings [c].fLocal = macroDouble(options, p + "fraction-f-local", fractionSettings [c].fLocal);
			fractionSettings [c].tileSize = (int) Math.round(macroDouble(options, p + "fraction-tile",
					fractionSettings [c].tileSize));
			fractionSettings [c].bgPercentile = macroDouble(options, p + "fraction-bg-percentile",
					fractionSettings [c].bgPercentile);
			if(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL.equals(chosenAlgorithms [c])){
				/*	LOCAL FRACTION floors its surface at the global threshold, which takes the global signal percentile.
				 *	Its dialog does not offer that percentile and its settings file does not record it, so a macro cannot
				 *	set it either: a value read here would make a run that its own settings file does not reproduce. */
				if(macroValue(options, p + "fraction-signal-percentile") != null){
					addMacroWarning("'" + p + "fraction-signal-percentile' is not used by LOCAL FRACTION: its lower bound keeps"
							+ " the signal percentile " + Numbers.exact(fractionSettings [c].signalPercentileGlobal, 2)
							+ " (LOCAL FRACTION offers no setting for it); the tiles take '" + p + "fraction-signal-percentile-local'");
				}
			}else{
				fractionSettings [c].signalPercentileGlobal = macroDouble(options,
						p + "fraction-signal-percentile", fractionSettings [c].signalPercentileGlobal);
			}
			fractionSettings [c].signalPercentileLocal = macroDouble(options,
					p + "fraction-signal-percentile-local", fractionSettings [c].signalPercentileLocal);
		}else if(chosenAlgorithms [c].equals(EXPANSION_SEEDS)){
			/* All three seed sources' parameters are accepted regardless of the chosen source */
			expansionSettings [c] = ciliaQ_Prep_jnh.expansion.ExpansionSettings.initDefault();
			expansionSettings [c].seedSource = macroChoice(options, p + "exp-seeds",
					ciliaQ_Prep_jnh.expansion.ExpansionSettings.seedSources,
					expansionSettings [c].seedSource);
			expansionSettings [c].lowThrAlgorithm = macroChoice(options, p + "exp-low",
					ciliaQ_Prep_jnh.expansion.ExpansionSettings.lowThrAlgorithms,
					expansionSettings [c].lowThrAlgorithm);
			expansionSettings [c].customLowThr = macroDouble(options, p + "exp-low-thr",
					expansionSettings [c].customLowThr);
			expansionSettings [c].seedThrAlgorithm = macroChoice(options, p + "exp-seed-alg",
					ciliaQ_Prep_jnh.expansion.ExpansionSettings.lowThrAlgorithms,
					expansionSettings [c].seedThrAlgorithm);
			expansionSettings [c].customSeedThr = macroDouble(options, p + "exp-seed-thr", expansionSettings [c].customSeedThr);
			expansionSettings [c].minPieceSize = (int) Math.round(
					macroDouble(options, p + "exp-min-piece", expansionSettings [c].minPieceSize));
			readRidgeMacro(options, p + "exp-ridge-", expansionSettings [c].ridge);	// Every ridge key, prefixed exp-
			expansionSettings [c].spotDiameter = macroDouble(options, p + "exp-spot-diameter", expansionSettings [c].spotDiameter);
			expansionSettings [c].spotSensitivity = macroDouble(options, p + "exp-spot-contrast", expansionSettings [c].spotSensitivity);
		}else if(chosenAlgorithms [c].equals(SPOT_DETECTION)){
			/* min-intensity accepts the literal word 'auto', which is what createRecordString writes. */
			spotSettings [c] = ciliaQ_Prep_jnh.spot_detection.SpotSettings.initDefault();
			spotSettings [c].diameter = macroDouble(options, p + "spot-diameter", spotSettings [c].diameter);
			spotSettings [c].variation = macroDouble(options, p + "spot-variation", spotSettings [c].variation);
			spotSettings [c].sensitivity = macroDouble(options, p + "spot-contrast", spotSettings [c].sensitivity);
			spotSettings [c].scaleRatio = macroDouble(options, p + "spot-ratio", spotSettings [c].scaleRatio);
			String minTxt = macroValue(options, p + "spot-min-intensity");
			if(minTxt == null || minTxt.length() == 0 || minTxt.equalsIgnoreCase("auto")){
				spotSettings [c].autoMinIntensity = true;
			}else{
				spotSettings [c].autoMinIntensity = false;
				spotSettings [c].minIntensity = macroDouble(options, p + "spot-min-intensity", spotSettings [c].minIntensity);
			}
		}else if(chosenAlgorithms [c].equals("CANNY 3D")){
			cannySettings [c] = ProcessSettings.initDefault();
			cannySettings [c].setGaussSigma(macroDouble(options, p + "canny-sigma", cannySettings [c].getGaussSigma()));
			cannySettings [c].setCannyAlpha(macroDouble(options, p + "canny-alpha", cannySettings [c].getCannyAlpha()));
			cannySettings [c].setLowThresholdAlgorithm(macroChoice(options, p + "canny-low",
					ProcessSettings.thrAlgorithms,
					cannySettings [c].getLowThresholdAlgorithm()));
			cannySettings [c].setHighThresholdAlgorithm(macroChoice(options, p + "canny-high",
					ProcessSettings.thrAlgorithms,
					cannySettings [c].getHighThresholdAlgorithm()));
			cannySettings [c].setLowThr(macroDouble(options, p + "canny-low-thr", 
					cannySettings [c].getLowThreshold()));
			cannySettings [c].setHighThr(macroDouble(options, p + "canny-high-thr",
					cannySettings [c].getHighThreshold()));
		}
	}
	return true;
}

/**
 * The macro keys that reproduce one set of ridge settings, for the macro recorder (createRecordString). The prefix is
 * "c<n>-ridge-" for ridge detection, or "c<n>-exp-ridge-" for the ridge seeds of expansion from seeds. Both read the
 * same keys (readRidgeMacro), so both are written here. What is written:
 * 	- every number and choice, also when it equals the default: width, sensitivity, minimum length, z method, copy
 * 	  ratio, kink angle, short pieces, z-profile smoothing and the three turn values;
 * 	- the maximum length only when it is limited, since 0 (unlimited) is what a missing key means;
 * 	- the switches only when they differ from their default, since those defaults are part of the macro language;
 * 	- sigma and the two thresholds only when set by hand (advanced override). Otherwise they are derived from each image
 * 	  and must not be pinned to the values of the image the macro was recorded on.
 * Numbers are written with Numbers.exact: as many decimals as reading them back needs, always with a dot. A sensitivity
 * of 0.0908 is therefore recorded as 0.0908, not 0.091, and a run in German number format records 1.500, not 1,500.
 * Since every number is recorded, a macro recorded today finds the same filaments in a later version even if that
 * version changes a default, e.g. the turn angle.
 *
 * @param key	the prefix of every key, "c<n>-ridge-" or "c<n>-exp-ridge-"
 * @param rs	the ridge settings to record
 * @return the keys, each followed by a space
 */
private String recordRidge(String key, ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs){
	String s = "";
	s += key + "width=" + Numbers.exact(rs.lineWidth, 3) + " ";
	s += key + "sensitivity=" + Numbers.exact(rs.sensitivity, 3) + " ";
	s += key + "min-length=" + Numbers.exact(rs.minLength, 3) + " ";
	if (rs.maxLength > 0)
		s += key + "max-length=" + Numbers.exact(rs.maxLength, 3) + " ";
	if (!rs.resolveCrossings)
		s += key + "no-crossings ";
	if (rs.darkLine)
		s += key + "dark ";
	if (!rs.correctPosition)
		s += key + "no-correct-position ";
	if (!rs.estimateWidth)
		s += key + "no-estimate-width ";
	if (!rs.extendLine)
		s += key + "no-extend-line ";

	// Z method, short pieces and every number always;
	// the clean-up switches only when they differ from the default (see above)
	s += key + "z=" + rs.zMethodToken() + " ";
	if (rs.copyRule)
		s += key + "copy-rule ";
	s += key + "copy-ratio=" + Numbers.exact(rs.copyRatio, 3) + " ";
	s += key + "copy-reach=" + Numbers.exact(rs.copyReach, 3) + " ";
	if (rs.kinkRule)
		s += key + "kink-rule ";
	s += key + "kink-angle=" + Numbers.exact(rs.kinkAngle, 3) + " ";
	if (rs.branchRule)
		s += key + "branch-rule ";
	s += key + "short-pieces=" + rs.shortPiecesToken() + " ";
	s += key + "trim-forks=" + Numbers.exact(rs.trimForks, 3) + " ";
	if (rs.crossingRule)
		s += key + "crossing-rule ";
	if (rs.parallelRule)
		s += key + "parallel-rule ";
	if (!rs.turnRelease)
		s += key + "no-turn-release ";
	s += key + "z-smoothing=" + Numbers.exact(rs.zProfileSmoothing, 3) + " ";
	s += key + "turn-angle=" + Numbers.exact(rs.turnAngle, 3) + " ";
	s += key + "turn-tangent=" + Numbers.exact(rs.turnTangent, 3) + " ";
	s += key + "turn-continuity=" + Numbers.exact(rs.turnContinuity, 3) + " ";

	/*
	 * Record the advanced values only when the user overrode them, so a recorded
	 * macro reproduces the run exactly without pinning values that should stay
	 * derived.
	 */
	if (rs.advancedOverride) {
		s += key + "sigma=" + Numbers.exact(rs.sigma, 6) + " ";
		s += key + "upper=" + Numbers.exact(rs.upperThreshold, 6) + " ";
		s += key + "lower=" + Numbers.exact(rs.lowerThreshold, 6) + " ";
	}
	return s;
}

/**
 * The macro option string that reproduces the current run when passed back to this plugin, for ImageJ's macro
 * recorder. It holds:
 * 	- the keys for the whole run: process, keep-awake (only when on), output, number-format, segmentation-style and
 * 	  channels;
 * 	- per channel (prefix "c<n>-"): the channel number, the unsegmented copy (c<n>-duplicate or c<n>-no-duplicate),
 * 	  the preprocessing steps that are on, the method with the parameters it uses, and the stack handling (not for
 * 	  CANNY 3D, which handles the stack itself).
 * Every per-channel setting is written as keys, never as settings=[file]. Since the string holds every value it needs,
 * a recorded macro still runs after the report it came from was moved or deleted.
 *
 * New in V0.2.1: the task as chosen, keep-awake, c<n>-no-duplicate and exact numbers. v0.2.0 always recorded the active
 * image and wrote numbers with 3 or 6 decimals in the chosen number format, so a recorded macro could run with other
 * values than the run it was recorded from. This is now corrected, too.
 * 
 * Mirrors CiliaQMain.createRecordString.
 *
 * @return the option string; each key is followed by a space
 */
 private String createRecordString(){
	String s = "";
	// New in V0.2.1: the task as chosen (the reader reads it now); the multi-file mode needs its dialog, so it records the active image
	s += "process=[" + (selectedTaskVariant.equals(taskVariant[1]) ? taskVariant[0] : selectedTaskVariant) + "] ";
	if(keepAwake) {
		// New in V0.2.1: recorded (a macro flag; not part of the settings file)
		s += "keep-awake ";
	}
	s += "output=[" + chosenOutputName + "] ";
	s += "number-format=[" + ChosenNumberFormat + "] ";
	s += "segmentation-style=[" + chosenImageStyle + "] ";
	s += "channels=" + channelIDs.length + " ";
	for(int c = 0; c < channelIDs.length; c++){
		String p = "c" + (c + 1) + "-";
		
		s += p + "nr=" + df0.format(channelIDs[c]) + " ";
		
		if (includeDuplicateChannel[c])
			s += p + "duplicate ";
		else
			s += p + "no-duplicate ";	// both directions explicit: a macro with neither key keeps no copy, with a warning
		if (medianFilter[c])
			s += p + "median=" + Numbers.exact(medianRadius[c], 3) + " ";
		if (preBlur[c])
			s += p + "preblur=" + Numbers.exact(preBlurRadius[c], 3) + " ";
		if (subtractBackground[c])
			s += p + "subtract-bg=" + Numbers.exact(subtractBGRadius[c], 3) + " ";
		if (divideBackground[c])
			s += p + "divide-bg=" + Numbers.exact(divideBGRadius[c], 3) + " ";
		if (additionalBlur[c])
			s += p + "blur=" + Numbers.exact(additionalBlurRadius[c], 3) + " ";
		
		s += p + "method=[" + chosenAlgorithms[c] + "] ";
		if (chosenAlgorithms[c].equals("CUSTOM threshold")) {
			s += p + "custom-thr=" + Numbers.exact(customThr[c], 6) + " ";
		} else if (chosenAlgorithms[c].equals("HYSTERESIS threshold")) {
			s += p + "hyst-low=[" + chosenLowAlg[c] + "] ";
			s += p + "hyst-high=[" + chosenHighAlg[c] + "] ";
			if (chosenLowAlg[c].equals(hystAlgorithms[0]))
				s += p + "hyst-low-thr=" + Numbers.exact(customLowThr[c], 6) + " ";
			if (chosenHighAlg[c].equals(hystAlgorithms[0]))
				s += p + "hyst-high-thr=" + Numbers.exact(customHighThr[c], 6) + " ";
		}else if(chosenAlgorithms [c].equals(RIDGE_DETECTION)){
			s += recordRidge(p + "ridge-", ridgeSettings[c]);	// Shared with the seed tool (exp-ridge-)
		}else if(ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(chosenAlgorithms [c])){
			s += p + "phansalkar-radius=" + Numbers.exact(phansalkarSettings[c].radius, 3) + " ";
			s += p + "phansalkar-k=" + Numbers.exact(phansalkarSettings[c].k, 6) + " ";
			s += p + "phansalkar-r=" + Numbers.exact(phansalkarSettings[c].r, 6) + " ";
			s += p + "phansalkar-p=" + Numbers.exact(phansalkarSettings[c].p, 6) + " ";
			s += p + "phansalkar-q=" + Numbers.exact(phansalkarSettings[c].q, 6) + " ";
		}else if(ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(
				chosenAlgorithms [c])){
			boolean loc = ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL.equals(
					chosenAlgorithms [c]);
			if(loc){
				s += p + "fraction-f-local=" + Numbers.exact(fractionSettings [c].fLocal, 6) + " ";
				s += p + "fraction-tile=" + df0.format(fractionSettings [c].tileSize) + " ";
				s += p + "fraction-f=" + Numbers.exact(fractionSettings [c].fGlobal, 6) + " ";
				s += p + "fraction-signal-percentile-local="
						+ Numbers.exact(fractionSettings [c].signalPercentileLocal, 3) + " ";
			}else{
				s += p + "fraction-f=" + Numbers.exact(fractionSettings [c].fGlobal, 6) + " ";
				s += p + "fraction-signal-percentile="
						+ Numbers.exact(fractionSettings [c].signalPercentileGlobal, 3) + " ";
			}
			s += p + "fraction-bg-percentile=" + Numbers.exact(fractionSettings [c].bgPercentile, 3) + " ";
		}else if(chosenAlgorithms [c].equals(EXPANSION_SEEDS)){
			s += p + "exp-seeds=[" + expansionSettings [c].seedSource + "] ";
			s += p + "exp-low=[" + expansionSettings [c].lowThrAlgorithm + "] ";
			if(expansionSettings [c].customValueForLowThreshold())
				s += p + "exp-low-thr=" + Numbers.exact(expansionSettings [c].customLowThr, 6) + " ";
			s += p + "exp-min-piece=" + df0.format(expansionSettings [c].minPieceSize) + " ";
			/* Only the chosen source's parameters are written, so a recorded macro says what actually
			 * mattered rather than three sets of numbers of which two were ignored. */
			if(expansionSettings [c].seedSource.equals(
					ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_RIDGE)){
				s += recordRidge(p + "exp-ridge-", expansionSettings [c].ridge);	// Every ridge setting
			}else if(expansionSettings [c].seedSource.equals(
					ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_HIGH)){
				s += p + "exp-seed-alg=[" + expansionSettings [c].seedThrAlgorithm + "] ";
				if(expansionSettings [c].customValueForSeedThreshold())
					s += p + "exp-seed-thr=" + Numbers.exact(expansionSettings [c].customSeedThr, 6) + " ";
			}else{
				s += p + "exp-spot-diameter=" + Numbers.exact(expansionSettings [c].spotDiameter, 3) + " ";
				s += p + "exp-spot-contrast=" + Numbers.exact(expansionSettings [c].spotSensitivity, 6) + " ";
			}
		}else if(chosenAlgorithms [c].equals(SPOT_DETECTION)){
			s += p + "spot-diameter=" + Numbers.exact(spotSettings [c].diameter, 3) + " ";
			s += p + "spot-variation=" + Numbers.exact(spotSettings [c].variation, 3) + " ";
			s += p + "spot-contrast=" + Numbers.exact(spotSettings [c].sensitivity, 6) + " ";
			s += p + "spot-ratio=" + Numbers.exact(spotSettings [c].scaleRatio, 3) + " ";
			s += p + "spot-min-intensity=" + (spotSettings [c].autoMinIntensity
					? "auto" : Numbers.exact(spotSettings [c].minIntensity, 6)) + " ";
		}else if(chosenAlgorithms [c].equals("CANNY 3D")){
			s += p + "canny-sigma=" + cannySettings [c].getGaussSigma() + " ";
			s += p + "canny-alpha=" + cannySettings [c].getCannyAlpha() + " ";
			s += p + "canny-low=[" + cannySettings [c].getLowThresholdAlgorithm() + "] ";
			s += p + "canny-high=[" + cannySettings [c].getHighThresholdAlgorithm() + "] ";
			/*	The custom values, so a recorded Canny 3D with "Custom Value" reproduces the run. */
			if(cannySettings [c].getLowThresholdAlgorithm().equals(ciliaQ_Prep_jnh.canny3d_thresholder.ProcessSettings.thrAlgorithms [0]))
				s += p + "canny-low-thr=" + Numbers.exact(cannySettings [c].getLowThreshold(), 6) + " ";
			if(cannySettings [c].getHighThresholdAlgorithm().equals(ciliaQ_Prep_jnh.canny3d_thresholder.ProcessSettings.thrAlgorithms [0]))
				s += p + "canny-high-thr=" + Numbers.exact(cannySettings [c].getHighThreshold(), 6) + " ";
		}
		if(!chosenAlgorithms [c].equals("CANNY 3D")){
			s += p + "stack=[" + chosenStackMethods [c] + "] ";
			if(histogram16bit [c])	s += p + "16-bit-histogram ";
		}
		if(separateTimesteps [c])	s += p + "separate-timesteps ";
	}
	return s;	// trailing space is harmless: macro options are space-separated
}

 /**
  * Divides each plane of a channel by its own background to even out uneven illumination or variable cilium intensity.
  * Since the result is a ratio, the output is a 32-bit image: 1 means as bright as the local background,
  * 2 twice as bright. This way, cilia at a dim image edge reach similar values as cilia in the bright center,
  * so a single threshold can segment both.
  *
  * The background of a plane is a Gaussian-blurred copy of that plane:
  *	- {@code radius} is the sigma of the blur, in pixels (not in calibrated units such as µm)
  *	- the blur is 2D and runs on each z-plane and time point separately, so neighbouring planes do not mix
  *	- the blurred copy keeps the channel's bit depth, so for 8- and 16-bit images the background is rounded to whole
  *	  numbers
  * Choose the radius clearly larger than the structures to keep (e.g. several times the cilium width). Otherwise the
  * blur follows the structures themselves, and dividing removes them along with the background.
  *
  * Where the background is 0, the ratio is not a number (0 / 0) or infinite (signal / 0). Since 8- and 16-bit
  * backgrounds are rounded, this can happen in regions with no or almost no signal, e.g. black squares from stitching,
  * or a background set to 0 by Subtract Background before this step. These voxels then carry NaN or Infinity in the
  * output.
  *
  * v0.2.1: performance optimization. Each plane is now read and written as a whole pixel array, instead of a
  * getVoxel/setVoxel call for every voxel and a new image for every plane. The value output is unchanged.
  * This method can be about 3 × faster (developer tests on private data).
  *
  * @param imp the image to divide. Only its first channel is read, and {@code imp} itself is not changed.
  * @param radius the sigma of the Gaussian blur that gives the background, in pixels
  * @return a new 32-bit image with one channel and the slices, frames, calibration and overlay of {@code imp}
  */
ImagePlus divideByBackground(ImagePlus imp, double radius) {
	ImagePlus outImp = IJ.createHyperStack("divided image", imp.getWidth(), imp.getHeight(), 1, imp.getNSlices(), imp.getNFrames(), 32);
	outImp.setCalibration(imp.getCalibration());
	outImp.setOverlay(imp.getOverlay());
	final int n = imp.getWidth() * imp.getHeight();
	
	for(int s = 0; s < imp.getNSlices(); s++) {
		for(int t = 0; t < imp.getNFrames(); t++) {
			if(keepAwake) {
				stayAwake();
			}

			// The background: a copy of the plane, blurred at the channel's bit depth (New in v0.2.1: use ImageProcessor instead of voxel-wise copy-writing)
			ij.process.ImageProcessor plane = imp.getStack().getProcessor(imp.getStackIndex(1, s+1, t+1));
			ij.process.ImageProcessor background = plane.duplicate();
			background.blurGaussian(radius);

			if(keepAwake) {
				stayAwake();
			}

			float [] divided = (float []) outImp.getStack().getPixels(outImp.getStackIndex(1, s+1, t+1));
			for(int i = 0; i < n; i++) {
				divided [i] = (float) ((double) plane.getf(i) / (double) background.getf(i));
			}
		}
	}
	return outImp;	
}

/**
 * Blurs each plane of an image with a 2D Gaussian, e.g. as the pre-blur that smooths noise before segmentation, so
 * that a threshold gives connected cilia instead of scattered speckles.
 *	- {@code radius} is the sigma of the blur, in pixels (not in calibrated units such as µm)
 *	- every channel, z-plane and time point is blurred separately, so neighbouring planes do not mix
 *	- the output keeps the bit depth of {@code imp}, so for 8- and 16-bit images the blurred values are rounded to
 *	  whole numbers
 *
 * v0.2.1: performance optimization. Each plane is now copied, blurred and written to the output as a whole pixel
 * array, instead of a getVoxel/setVoxel call for every voxel and a new image for every plane. The values are
 * unchanged, since the plane is still blurred at the image's bit depth, and the old voxel-wise copies did not change
 * any value. The method can now be 4.5 × faster (developer's tests with private data).
 *
 * @param imp the image to blur; it is not changed
 * @param radius the sigma of the Gaussian blur, in pixels
 * @return a new image with the dimensions, bit depth, calibration and overlay of {@code imp}
 */
ImagePlus blurGaussian(ImagePlus imp, double radius) {
	ImagePlus outImp = IJ.createHyperStack("blurred image", imp.getWidth(), imp.getHeight(), 
			imp.getNChannels(), imp.getNSlices(), imp.getNFrames(), imp.getBitDepth());
	outImp.setCalibration(imp.getCalibration());
	outImp.setOverlay(imp.getOverlay());
	for(int c = 0; c < imp.getNChannels(); c++) {
		for(int s = 0; s < imp.getNSlices(); s++) {
			for(int t = 0; t < imp.getNFrames(); t++) {
				if(keepAwake) {
					stayAwake();
				}

				// A blurred copy of the plane, copied into the output's own array (which outImp's processor may share)
				ij.process.ImageProcessor plane = imp.getStack().getProcessor(imp.getStackIndex(c+1, s+1, t+1)).duplicate();
				plane.blurGaussian(radius);
				System.arraycopy(plane.getPixels(), 0, 
						outImp.getStack().getPixels(outImp.getStackIndex(c+1, s+1, t+1)), 0,
						imp.getWidth() * imp.getHeight());
			}
		}
	}
	
	return outImp;	
}

/**
 * New V0.2.1: writes the ERROR and NOTE messages of this image (ProgressReporter.getNotes) as the last section of its
 * report, after every section importSettings reads channel settings from. The warnings of the settings check before the
 * run (validateSettings, warn) come first, as WARNING, in every image's report.
 */
private void appendNotes(TextCollector tp, int task){
	java.util.List<String> notes = new java.util.ArrayList<String>();
	for(int i = 0; i < checkWarnings.size(); i++) {
		notes.add("WARNING	" + checkWarnings.get(i));
	}
	notes.addAll(progress.getNotes(task));
	if(notes.isEmpty())	return;
	tp.append("");
	tp.append("Warnings, notes and errors for this image");
	for(int i = 0; i < notes.size(); i++){
		String note = notes.get(i);
		int tab = note.indexOf("	");
		String line = note.substring(tab + 1).replaceFirst("^Task \\d+(/\\d+)?(, |: )", "").replace("\n", " ")
				.replace("Segmented channel", "segmented channel").replace("Segmentation style", "segmentation style");
		tp.append("	" + note.substring(0, tab) + "	" + line);
	}
}

private void addFooter(TextCollector tp, Date currentDate) {
	tp.append("");
	tp.append("Datafile was generated on " + FullDateFormatter2.format(currentDate) + " by '" + PLUGIN_NAME
			+ "', an ImageJ plug-in by Jan Niklas Hansen (jan.hansen@uni-bonn.de, https://github.com/hansenjn/CiliaQ_Preparator).");
	tp.append("The plug-in '" + PLUGIN_NAME + "' is distributed in the hope that it will be useful,"
			+ " but WITHOUT ANY WARRANTY; without even the implied warranty of"
			+ " MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.");
	tp.append("Plug-in version:	V" + PLUGIN_VERSION);
	tp.append("ImageJ version:	" + IJ.getFullVersion()); // NEW in V0.2.0

	// From V0.2.1 - provenance for 3D ImageJ Suite reproducibility (used by Canny 3D and Hysteresis).
	// Recorded only when a method that relies on it was selected; thresholding behaviour can change between versions.
	boolean any3DSuite = false;
	for (int c = 0; c < channelIDs.length; c++)
		if ("CANNY 3D".equals(chosenAlgorithms[c]) || "HYSTERESIS threshold".equals(chosenAlgorithms[c])) {
			any3DSuite = true;
			break;
		}
	if (any3DSuite)
		tp.append("3D ImageJ Suite version:	" + mcib3dVersion());
}

/**
 * New in V0.2.1
 * 
 * The marks at the start of the slice labels of a segmented channel in the saved image, followed by the
 * original slice label, e.g. "segm labels Channel 2 S3/42 T1/1". Users or the software CiliaQ can then
 * read them:
 * 	- "segm " says that the channel is segmented (CiliaQ v0.2.2, start-up check 1);
 * 	- "segm labels " says that the channel holds object labels (ridge detection, expansion from seeds).
 * Since both start with "segm ", a CiliaQ version that knows only the first mark still recognises a label channel as
 * segmented. Since the marks travel with the image, CiliaQ knows which channels to analyse, and how, even when a
 * _CQP.tif is opened without its report, e.g. after it was renamed, moved to another folder or sent to a colleague.
 */
static final String SEGM_MARK = "segm ", SEGM_LABELS_MARK = "segm labels ";

/**
 * New in V0.2.1
 * 
 * The mark for one channel of the output image:
 * 	- SEGM_LABELS_MARK if the channel was segmented into object labels (ridge detection, expansion from seeds);
 * 	- SEGM_MARK if it was segmented by any other method;
 * 	- null if it was not segmented, so its slice labels stay as they are.
 * Since the mark follows from the method chosen for the channel, a raw channel is never marked, and a label channel is
 * never offered to CiliaQ as a binary mask. A channel of touching cilia segmented by expansion from seeds, for example,
 * can then be analysed object by object in CiliaQ rather than as one merged object.
 *
 * @param channel	the channel of the output image, 1-based, counted before any channel copies are added
 * @return the mark, or null if the channel is not segmented
 */
private String segmentationMark(int channel){
	String mark = null;
	for(int i = 0; i < channelIDs.length; i++){
		if(channelIDs [i] != channel)	continue;
		// A label method wins over any other method chosen for the same channel: a label image read as a plain mask would merge its objects
		if(RIDGE_DETECTION.equals(chosenAlgorithms [i]) || EXPANSION_SEEDS.equals(chosenAlgorithms [i]))	return SEGM_LABELS_MARK;
		mark = SEGM_MARK;
	}
	return mark;
}

/**
 * Marks the segmented channels of an output image that holds only the input image's channels (no
 * channel copies added). Every plane of such a channel, in all slices and all frames, gets a slice label made of:
 * 	- the mark of its channel (segmentationMark), and
 * 	- the input image's slice label for that plane, or "Channel c Ss/n Tt/n" if the input has none.
 * The planes of the other channels keep the input image's slice label, or get "Channel c Ss/n Tt/n" if the input has none.
 * Since the output with channel copies is labelled the same way, every saved image tells its segmented channels apart
 * from its raw ones, whichever output option was chosen. When you scroll through a saved _CQP.tif in Fiji, for example,
 * the label above the image shows whether the channel on screen is a segmentation or the original intensities.
 * In v0.2.0, an image saved without raw copies of the segmented channels carried no mark.
 *
 * New in V0.2.1
 * 
 * @param outImp	the output image; its slice labels are set
 * @param imp	the input image, with the same channels, slices and frames as outImp, from which the slice labels are taken
 */
private void markSegmentedChannels(ImagePlus outImp, ImagePlus imp){
	for(int c = 0; c < outImp.getNChannels(); c++){
		String mark = segmentationMark(c+1);
		for(int s = 0; s < outImp.getNSlices(); s++){
			for(int f = 0; f < outImp.getNFrames(); f++){
				String label = null;
				try{
					label = imp.getStack().getSliceLabel(imp.getStackIndex(c+1, s+1, f+1));
				}catch(Exception e){
					// e.g. a virtual stack whose label cannot be read: use the generic label below
					label = null;
				}
				if(label == null || label.isEmpty()){
					label = "Channel " + (c+1) + " S" + (s+1) + "/" + outImp.getNSlices()
						+  " T" + (f+1) + "/" + outImp.getNFrames();
				}
				outImp.getStack().setSliceLabel((mark == null ? "" : mark) + label, outImp.getStackIndex(c+1, s+1, f+1));
			}		}
	}
}

/**
 * A copy of one channel of an image, with all its slices and frames, as a single-channel image of the same bit depth.
 * Since the segmentation methods, their statistics and their preprocessing work on one channel at a time, they get
 * such a copy. Preprocessing can therefore change the copy without changing the user's image. A Subtract Background
 * or a median filter applied before thresholding, for example, never reaches the image that is saved as the raw channel.
 *
 * The copy keeps:
 * 	- the calibration (a copy of it), so methods that use the voxel size, such as spot detection and the z methods of
 * 	  ridge detection, measure the copy as they would the original;
 * 	- the overlay (a duplicate), only if copyOverlay is set.
 *
 * Changed in V0.2.1: copied plane by plane (copyPlane) instead of voxel by voxel; the values are the same, and the copy
 * is about 40 × faster (developer's test on private data).
 *
 * @param imp	the image to copy from
 * @param channel	the channel to copy, 1-based (1 <= channel <= the number of channels of imp)
 * @param adjustDisplayRangeTo12bit	if true, the display range is set to 0-4095, the range of 12-bit camera data stored
 * 									in a 16-bit image, so such a copy looks right when shown
 * @param copyOverlay	if true and imp has an overlay, the copy gets a duplicate of it
 * @return the new single-channel image
 */
private ImagePlus copyChannel(ImagePlus imp, int channel, boolean adjustDisplayRangeTo12bit, boolean copyOverlay){
	ImagePlus impNew = IJ.createHyperStack("channel image", imp.getWidth(), imp.getHeight(), 1, imp.getNSlices(), imp.getNFrames(), imp.getBitDepth());
	for(int s = 0; s < imp.getNSlices(); s++){
		for(int f = 0; f < imp.getNFrames(); f++){
			copyPlane(imp.getStack(), imp.getStackIndex(channel, s+1, f+1)-1,
					impNew.getStack(), impNew.getStackIndex(1, s+1, f+1)-1);
		}
	}
	if(adjustDisplayRangeTo12bit) {
		impNew.setDisplayRange(0, 4095);
	}
	if(copyOverlay && imp.getOverlay() != null) {
		impNew.setOverlay(imp.getOverlay().duplicate());
	}
	impNew.setCalibration(imp.getCalibration());
	return impNew;
}

/**
 * Copies one plane of a stack into a plane of another stack of the same width and height.
 *	- same bit depth: the whole pixel array, into the target's own array (which the processor of its ImagePlus may
 *	  share), so the values are identical; copyChannel is about 40 × and getSelectedTimepoints about 75 × faster
 *	  this way than with a getVoxel / setVoxel per voxel as done in other copy calls in previous versions
 *    (developer's tests on private data)
 *	- another bit depth, e.g. into an output promoted to 16-bit to hold more than 255 labels: voxel by voxel, and
 *	  setVoxel converts the values, as the voxel-wise copies before V0.2.1 did
 *
 * New in V0.2.1
 *
 * @param from		the stack to copy from
 * @param fromIndex	the plane to copy, 0-based
 * @param to		the stack to copy into, with the width and height of from
 * @param toIndex	the plane to copy into, 0-based
 */
private static void copyPlane(ImageStack from, int fromIndex, ImageStack to, int toIndex){
	Object source = from.getPixels(fromIndex+1), target = to.getPixels(toIndex+1);
	if(source.getClass() == target.getClass()){
		// the same bit depth: the pixel array as it is
		System.arraycopy(source, 0, target, 0, from.getWidth() * from.getHeight());
		return;
	}
	// another bit depth, e.g. an output promoted for labels: setVoxel converts the values as before
	for(int y = 0; y < from.getHeight(); y++){
		for(int x = 0; x < from.getWidth(); x++){
			to.setVoxel(x, y, toIndex, from.getVoxel(x, y, fromIndex));
		}
	}
}

/**
 * The fraction-of-range threshold per time step.
 *
 * Mirrors getThresholds, and deliberately reuses the SAME stack-processing branches, so the two new
 * methods honour the user's "apply threshold determined in ..." choice exactly as every existing
 * method does. In particular, for the maximum-projection option both the global statistics AND the
 * local tile grid are computed on the projection and the resulting surface is applied to every slice.
 *
 * Statistics come from the image passed in, which the caller has already pre-blurred, background
 * subtracted/divided and post-blurred.
 */
private ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result [][] getFractionThresholds(
		ImagePlus imp, ciliaQ_Prep_jnh.fraction_threshold.FractionSettings st, boolean localMethod,
		String chosenMethod, boolean separateTimeSteps, ProgressReporter progress){
	int startGroup = 1, endGroup = imp.getNFrames();
	int nGroups = separateTimeSteps ? (endGroup-startGroup+1) : 1;
	ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result [][] out =
			new ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result [nGroups][];
	for(int i = 0; i < nGroups; i++){
		int from = separateTimeSteps ? startGroup + i : startGroup;
		int to = separateTimeSteps ? startGroup + i : endGroup;
		ImagePlus selectedImp = getSelectedTimepoints(imp, from, to, false);
		if(chosenMethod.equals(STACK_PER_SLICE)){
			/*	One statistic set, and for the local method one whole surface, PER SLICE. This is
			 *	the case the option exists for - a stack whose brightness changes with depth. */
			int nSl = imp.getNSlices();
			out [i] = new ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result [nSl];
			for(int sl = 0; sl < nSl; sl++){
				if(keepAwake)	stayAwake();
				
				// With pooled time steps, slice s of every frame together
				ImagePlus oneSlice = !separateTimeSteps && imp.getNFrames() > 1 ? getSliceOfEveryFrame(selectedImp, sl + 1)
						: getSingleSlice(selectedImp, sl + 1);
				out [i][sl] = ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.compute(
						oneSlice, st, localMethod);
				oneSlice.changes = false;
				oneSlice.close();
			}
		}else{
			ImagePlus statsImp = selectedImp;
			if(chosenMethod.equals(STACK_MIP)){
				statsImp = maximumProjection(selectedImp, 1, selectedImp.getStackSize());
			}
			out [i] = new ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result [] {
					ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.compute(statsImp, st, localMethod) };
			if(statsImp != selectedImp){
				statsImp.changes = false;
				statsImp.close();
			}
		}
		selectedImp.changes = false;
		selectedImp.close();
		System.gc();
		progress.addToBar(0.8/nGroups);
	}
	return out;
}

/**	@return one slice across every frame of a single-channel image,
 *	as a stack of copies of those planes, for
 *	per-slice statistics with pooled time steps.
 **/
private ImagePlus getSliceOfEveryFrame(ImagePlus imp, int slice){
	ImageStack st = new ImageStack(imp.getWidth(), imp.getHeight());
	for(int t = 1; t <= imp.getNFrames(); t++){
		st.addSlice(imp.getStack().getProcessor(imp.getStackIndex(1, slice, t)).duplicate());
	}
	ImagePlus out = new ImagePlus(imp.getTitle() + "_s" + slice + "_all_frames", st);
	out.setCalibration(imp.getCalibration());
	return out;
}

/**	@return a one-slice ImagePlus copy of the given slice, for per-slice statistics. */
private ImagePlus getSingleSlice(ImagePlus imp, int slice){
	ImageStack st = new ImageStack(imp.getWidth(), imp.getHeight());
	st.addSlice(imp.getStack().getProcessor(Math.min(slice, imp.getStackSize())).duplicate());
	ImagePlus out = new ImagePlus(imp.getTitle() + "_s" + slice, st);
	out.setCalibration(imp.getCalibration());
	return out;
}

/**
 * SegmentImage for a threshold SURFACE.
 *
 * Identical to segmentImage except that the comparison value is looked up per (x,y). Kept as a separate
 * method rather than overloading segmentImage with a nullable surface.
 */
private void segmentImageWithSurface(ImagePlus imp,
		ciliaQ_Prep_jnh.fraction_threshold.FractionThreshold.Result r, int z, ImagePlus impTemp,
		int zTemp){
	segmentImageWithSurface(imp, r.surface, r.width, r.global, z, impTemp, zTemp, false);	// FRACTION: at or above the surface
}

/**
 *	SegmentImage for a threshold SURFACE, shared by the LOCAL FRACTION and PHANSALKAR methods.
 *
 *	Takes the raw surface rather than either method's result type, so a second surface method needs no
 *	second apply path. A null surface falls back to the scalar, which is what the global FRACTION method
 *	uses.
 *	@param strict: keep only voxels ABOVE the surface (PHANSALKAR, as Phansalkar's method and Fiji's Auto
 *	Local Threshold); otherwise voxels at or above it are kept (FRACTION).
 */
private void segmentImageWithSurface(ImagePlus imp, float [] surface, int surfaceWidth,
		double scalarThreshold, int z, ImagePlus impTemp, int zTemp, boolean strict){
	double maxValue = Math.pow(2.0, imp.getBitDepth()) - 1;
	for(int x = 0; x < imp.getWidth(); x++){
		for(int y = 0; y < imp.getHeight(); y++){
			double threshold = surface == null ? scalarThreshold : surface [y * surfaceWidth + x];
			double pxintensity = impTemp.getStack().getVoxel(x,y,zTemp);
			if(pxintensity < threshold || (strict && pxintensity == threshold) || staysBackground(pxintensity)){
				imp.getStack().setVoxel( x, y, z, 0.0);
			}else{
				countSegmentedVoxel(imp, x, y, z, pxintensity);		// zero-intensity loss warning, infinite voxels
				if(keepIntensities == false){
					imp.getStack().setVoxel( x, y, z, maxValue);
				}
			}
		}
	}
}

/**
 * Determine thresholds as [time step][slice], so the per-slice option shares the apply loop.
 *
 * STACK_PER_SLICE needs one threshold per slice, whereas every other mode has only one per time step.
 * Instead of a second array the apply loop would have to branch on, every mode returns this 2D shape:
 * the per-slice mode fills the inner (slice) dimension; every other mode is delegated to getThresholds
 * and its one-per-time-step result is wrapped as a single inner entry, which thresholdAt() then
 * broadcasts across slices. One code path in the apply loop means the per-slice option cannot drift out
 * of step with the existing ones.
 *
 * @return thresholds[timeStep][slice]; the slice dimension is length 1 for every non-per-slice mode
 */
private double [][] getThresholdsPerSlice (ImagePlus imp, String chosenMethod, String chosenAlg,
		boolean seperateTimeSteps, ProgressReporter progress){
	// Every mode except per-slice already produces one threshold per time step: reuse getThresholds
	// and wrap each value as a 1-element slice row (thresholdAt broadcasts it to all slices).
	if(!chosenMethod.equals(STACK_PER_SLICE)){
		double [] flat = getThresholds(imp, chosenMethod, chosenAlg, seperateTimeSteps, progress);
		double [][] out = new double [flat.length][1];
		for(int i = 0; i < flat.length; i++)	out [i][0] = flat [i];
		return out;
	}
	
	// Per-slice: one group per frame when time steps are separate, otherwise a single pooled group.
	int startGroup = 1, endGroup = imp.getNFrames();
	int nGroups = seperateTimeSteps ? (endGroup - startGroup + 1) : 1;
	double [][] out = new double [nGroups][];
	for(int g = 0; g < nGroups; g++){
		// from..to selects this group's frame(s): one frame when separate, all frames when pooled.
		int from = seperateTimeSteps ? startGroup + g : startGroup;
		int to = seperateTimeSteps ? startGroup + g : endGroup;
		ImagePlus selectedImp = getSelectedTimepoints(imp, from, to, false);
		
		/*
		 * One threshold per SLICE.
		 * 
		 * When time steps are pooled, slice s's threshold comes from slice s of every frame together
		 * (one histogram of those planes).
		 */
		int nSl = imp.getNSlices();
		boolean acrossFrames = !seperateTimeSteps && imp.getNFrames() > 1;
		out [g] = new double [nSl];
		for(int sl = 0; sl < nSl; sl++){
			if(keepAwake)	stayAwake();
			if(acrossFrames){
				ImagePlus planes = getSliceOfEveryFrame(selectedImp, sl + 1);
				out [g][sl] = getHistogramThreshold(planes, chosenAlg);
				planes.changes = false;
				planes.close();
			}else{
				out [g][sl] = getSingleSliceImageThreshold(selectedImp, sl + 1, chosenAlg);
			}
		}
		selectedImp.changes = false;
		selectedImp.close();
		System.gc();
		progress.addToBar(0.8/nGroups);
	}
	return out;
}

/**
 *	For methods that connect objects across slices, a per-slice threshold is not meaningful, so
 *	STACK_PER_SLICE is mapped to STACK_POOLED. Without this the value falls through to the "no stack"
 *	branch and the threshold would come from SLICE 1 ALONE - a silent and much worse answer than
 *	pooling. validateAgainstImage notes this substitution for each image it applies to.
 */
private String stackMethodForStackWideMethod(String chosenMethod){
	return STACK_PER_SLICE.equals(chosenMethod) ? STACK_POOLED : chosenMethod;
}

/**	@return the threshold for one time step and slice, broadcasting whichever dimension is collapsed. */
private double thresholdAt(double [][] thr, int t, int s){
	double [] row = thr [thr.length == 1 ? 0 : Math.min(t, thr.length - 1)];
	return row [row.length == 1 ? 0 : Math.min(s, row.length - 1)];
}

/**
 * Determine one intensity threshold per time step, honouring the chosen stack-handling mode.
 *
 * Two layouts of the returned array:
 *  - separate time steps ON  -> one entry per frame, each thresholded from that frame alone;
 *  - separate time steps OFF -> a single entry (index 0) computed from all frames pooled.
 *
 * Within each group the stack-handling mode decides WHERE the threshold is read from:
 *  - STACK_POOLED -> the pooled histogram of the whole (multi-slice) stack;
 *  - STACK_MIP    -> the maximum-intensity projection, thresholded as one 2D image;
 *  - otherwise    -> the first slice only (the "no stack" case).
 * STACK_PER_SLICE is NOT handled here - it returns one value per slice and so goes through
 * getThresholdsPerSlice instead.
 *
 * @return thresholds indexed by time step (length 1 when time steps are pooled)
 */
private double [] getThresholds (ImagePlus imp, String chosenMethod, String chosenAlg, 
		boolean seperateTimeSteps, ProgressReporter progress){
	int startGroup = 1, endGroup = imp.getNFrames();
	ImagePlus selectedImp;
	double thresholds [] = {Double.NaN};
	if(seperateTimeSteps){
		thresholds = new double [endGroup-startGroup+1];
	}
	if(seperateTimeSteps){			
		for(int t = startGroup-1; t < endGroup; t++){
			// Threshold this one frame in isolation.
			selectedImp = getSelectedTimepoints(imp, t+1, t+1, false);
			if(chosenMethod.equals(STACK_POOLED)){
				thresholds [t-(startGroup-1)] = getHistogramThreshold(selectedImp, chosenAlg);
			}else if(chosenMethod.equals(STACK_MIP)){
				selectedImp = maximumProjection(selectedImp, 1, selectedImp.getStackSize());
				thresholds [t-(startGroup-1)] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);					
			}else{	// no stack: first slice only
				thresholds [t-(startGroup-1)] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);		
			}				
			selectedImp.changes = false;
			selectedImp.close();
			System.gc();
			progress.addToBar(0.8/(endGroup-startGroup+1));
		}
	}else{
		// One threshold from all frames pooled, stored at index 0.
		selectedImp = getSelectedTimepoints(imp, startGroup, endGroup, false);
		if(chosenMethod.equals(STACK_POOLED)){
			thresholds [0] = getHistogramThreshold(selectedImp, chosenAlg);
		}else if(chosenMethod.equals(STACK_MIP)){
			selectedImp = maximumProjection(selectedImp, 1, selectedImp.getStackSize());
			thresholds [0] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);	
		}else{	// no stack: first slice only
			thresholds [0] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);	
		}		
		progress.addToBar(0.8);
		selectedImp.changes = false;
		selectedImp.close();			
		System.gc();
	}
	return thresholds;
}

/**
 * New V0.2.1: Write mask metrics and warnings into `_CQP.txt`, so they can be found also later
 * @param procImp the segmented output, @param origImp the unmodified input, @param notSegmented the channels not
 * segmented because they hold no signal (no threshold was computed, so no threshold note)
 */
private void reportMaskMetrics(ImagePlus procImp, ImagePlus origImp, TextCollector tp1,
		ProgressReporter progress, int task, int tasks, boolean [] notSegmented){
	tp1.append("");
	tp1.append("Mask metrics per segmented channel");
	tp1.append("	Channel	Total voxels	Foreground voxels	Foreground %	Non-zero voxels in input");
	for(int c = 0; c < channelIDs.length; c++){
		if(keepAwake)	stayAwake();
		if(channelIDs [c] < 1 || channelIDs [c] > procImp.getNChannels())	continue;
		long total = 0, fg = 0, origNonZero = 0, keptNonZero = 0;
		for(int t = 0; t < procImp.getNFrames(); t++){
			for(int sl = 0; sl < procImp.getNSlices(); sl++){
				int iOut = procImp.getStackIndex(channelIDs [c], sl+1, t+1)-1;
				int iIn = origImp.getStackIndex(channelIDs [c], sl+1, t+1)-1;
				ij.process.ImageProcessor pOut = procImp.getStack().getProcessor(iOut+1);
				ij.process.ImageProcessor pIn = origImp.getStack().getProcessor(iIn+1);
				int n = procImp.getWidth() * procImp.getHeight();
				total += n;
				for(int i = 0; i < n; i++){
					// v == v: a number. A voxel that is not a number (NaN) counts as neither foreground nor signal
					float vOut = pOut.getf(i), vIn = pIn.getf(i);
					boolean outSet = vOut != 0f && vOut == vOut;
					if(outSet) {
						fg++;
					}
					if(vIn != 0f && vIn == vIn){
						origNonZero++;
						if(outSet) {
							keptNonZero++;	// non-zero in the input AND kept in the mask
						}
					}
				}
			}
		}
		double pct = total > 0 ? (100.0 * fg / total) : 0.0;
		tp1.append("	" + df0.format(channelIDs [c]) + "	" + total + "	" + fg + "	"
				+ df3.format(pct) + "	" + origNonZero);
		
		/*
		 * ZERO-INTENSITY LOSS. Written for every channel with segmented voxels, so the loss is visible in the
		 * archived record; only with keep intensities can a voxel be written as 0, so the binary styles read 0.
		 */
		if(maskVoxelCount != null && c < maskVoxelCount.length && maskVoxelCount [c] > 0){
			long lost = zeroIntensityVoxelCount [c];
			double lostPct = 100.0 * lost / maskVoxelCount [c];
			tp1.append("		Segmented voxels with zero intensity:	" + lost + " of "
					+ maskVoxelCount [c] + " (" + df3.format(lostPct) + "%)");
			if(lost > 0){
				progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c]
					+ ": " + lost + " of " + maskVoxelCount [c] + " segmented voxels ("
					+ df0.format(lostPct) + " %) have an original intensity of 0 and are therefore"
					+ " written as 0. CiliaQ treats only voxels > 0 as foreground, so it will see a"
					+ " smaller object than the segmentation found. This happens when a blur or another"
					+ " filter extends the mask over background that is exactly 0. Choose a binary"
					+ " segmentation style to keep them.", ProgressReporter.NOTIFICATION);
			}
		}

		/*	New in V0.2.1: segmented voxels that were +Infinity after preprocessing, e.g. Divide by Background where the
		 *	blurred background is 0 (at 8 bit around dim pixels or dim objects in an empty area). They pass every finite
		 *	threshold whatever their intensity, so they can make up most of a mask without being seen as such
		 *	(developer test on private tissue image data). */
		if(infiniteVoxelCount != null && c < infiniteVoxelCount.length && infiniteVoxelCount [c] > 0){
			/*	The share of the voxels that entered the mask (maskVoxelCount, counted with the infinite ones), not of the
			 *	output's non-zero voxels: with "keep intensities" a voxel that is 0 in the raw channel enters the mask but
			 *	is 0 in the output (the zero-intensity warning above). Expansion counts no maskVoxelCount; its labels are
			 *	all non-zero, so fg is its mask. */
			long inf = infiniteVoxelCount [c];
			long segmented = maskVoxelCount [c] > 0 ? maskVoxelCount [c] : fg;
			double infPct = 100.0 * inf / Math.max(1, segmented);
			tp1.append("		Segmented voxels that are infinite after preprocessing:	" + inf + " of " + segmented
					+ " (" + df3.format(infPct) + "%)");
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c]
				+ ": " + inf + " of " + segmented + " segmented voxels (" + df0.format(infPct) + " %) are infinite after"
				+ " preprocessing (e.g. Divide by Background, where the blurred background is 0: around dim pixels or dim"
				+ " objects in an empty area). They pass every finite threshold whatever their intensity, so check these"
				+ " parts of the mask, or use Subtract Background instead.", ProgressReporter.NOTIFICATION);
		}
		
		/*	The channel had nothing in it to begin with. Reported separately from the "kept every non-zero voxel"
		 *	warning because the cause and the fix are different: this is a wrong channel number or an
		 *	empty acquisition. */
		if(origNonZero == 0){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": channel " + channelIDs [c]
					+ " of the input has no voxel with a value other than 0, so the segmented output is empty too."
					+ " Check that the channel number is right.", ProgressReporter.NOTIFICATION);
			continue;
		}

		/*	
		 * V0.2.1
		 * Alert about problems with thresholding methods (if any).
		 * Produce one warning per channel.
		 * CANNY 3D is not counted as a threshold method here: its thresholds act on its edge filter, not on the
		 * channel's intensities, so the notes below would name the wrong cause; an empty channel gets its own note.
		 * */
		boolean canny = "CANNY 3D".equals(chosenAlgorithms [c]);
		boolean thresholdMethod = !(RIDGE_DETECTION.equals(chosenAlgorithms [c])
				|| SPOT_DETECTION.equals(chosenAlgorithms [c])
				|| EXPANSION_SEEDS.equals(chosenAlgorithms [c])
				|| canny
				|| notSegmented [c]);	// not segmented (no signal): no threshold was computed
		long zeroBackground = total - origNonZero;
		if(canny && fg == 0 && !notSegmented [c]){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c]
				+ ": no voxel passed the Canny 3D thresholds, so the segmented channel is empty.",
				ProgressReporter.NOTIFICATION);
		}else if(!thresholdMethod){
			// nothing to say about a threshold
		}else if(fg == 0){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": the threshold for channel "
				+ channelIDs [c] + " removed EVERYTHING - no voxel passed it, so the segmented channel"
				+ " is empty. The threshold is above the highest intensity.",
				ProgressReporter.NOTIFICATION);
		}else if(keptNonZero == origNonZero && zeroBackground == 0){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": the threshold for channel "
					+ channelIDs [c] + " removed 0 voxels - every voxel of the input passed it,"
					+ " so nothing was separated."
					+ " The threshold is at or below the lowest intensity.",
				ProgressReporter.NOTIFICATION);
		}else if(keptNonZero == origNonZero && fg == total){
			/*	Binary output with a threshold at or below 0: the zero background passes too (a voxel is removed only
			 *	if value < threshold), so every voxel of the channel is set to the maximum. */
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c]
				+ ": every voxel became foreground, also the " + zeroBackground + " voxels of the zero background -"
				+ " the threshold is at or below 0, so it separated nothing. Evaluate the output and consider"
				+ " refining the preprocessing, or use RIDGE or SPOT DETECTION instead.",
				ProgressReporter.NOTIFICATION);
		}else if(keptNonZero == origNonZero){
			/*	THRESHOLD HAD NO EFFECT. The input has a background of exactly 0, and the mask still kept every
			 *	non-zero voxel: the threshold sat below the lowest non-zero intensity, so it separated nothing,
			 *	and any other auto-threshold method below that value gives the identical mask. Typical for
			 *	exports rescaled from a low-bit source, e.g. 8-bit data saved as 16-bit. */
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelIDs [c]
				+ ": the segmentation kept every non-zero voxel of the input (" + origNonZero + "), so the"
				+ " threshold separated nothing beyond the zero background. Another auto-threshold method"
				+ " may give the same mask - evaluate the output and consider refining the preprocessing,"
				+ " or use RIDGE or SPOT DETECTION instead.",
				ProgressReporter.NOTIFICATION);
		}
	}
	tp1.append("");
}

/**
 * New in V0.2.1: true if every voxel of a single-channel image has the same
 * value, NaN ignored, within one time step and slice (1-based; 0 = all). Such
 * data carry no signal: every automatic threshold falls on that one value, and
 * a binary output floods, since a voxel is removed only if it lies below the
 * threshold.
 */
private static boolean isFlat(ImagePlus imp, int frame, int slice) {
	float first = Float.NaN, v;
	for (int t = (frame == 0 ? 1 : frame); t <= (frame == 0 ? imp.getNFrames() : frame); t++) {
		for (int s = (slice == 0 ? 1 : slice); s <= (slice == 0 ? imp.getNSlices() : slice); s++) {
			ij.process.ImageProcessor ip = imp.getStack().getProcessor(imp.getStackIndex(1, s, t));
			for (int i = 0; i < ip.getPixelCount(); i++) {
				v = ip.getf(i);
				if (v != v)
					continue; // NaN
				if (first != first)
					first = v;
				else if (v != first)
					return false;
			}
		}
	}
	return true;
}

/**
 * Which parts of a channel that get a threshold of their own  carry no signal (isFlat),
 * in the layout of the thresholds, [time step][slice]: one row when time steps are pooled,
 * one entry per row unless per slice. Each such part is reported; the caller then segments nothing
 * there. Only parts whose threshold is taken from and applied to exactly that
 * data are checked: one threshold for the whole channel is covered by the check
 * before segmentation. With per-slice thresholds pooled over several time steps,
 * slice s is checked across all of them, as its threshold comes from all of them.
 * A CUSTOM threshold has one row per time step even when the time steps are pooled,
 * so every time step without signal is left empty there too.
 * 
 * New in V0.2.1
 */
private boolean[][] flatParts(ImagePlus imp, int nGroups, int nPerGroup, int channelID, int task,
		ProgressReporter progress) {
	boolean[][] flat = new boolean[nGroups][nPerGroup];
	if (nGroups == 1 && nPerGroup == 1)
		return flat;
	// Per slice pooled over several time steps, slice s is checked across all of them
	boolean acrossFrames = nGroups == 1 && imp.getNFrames() > 1;
	for (int g = 0; g < nGroups; g++) {
		boolean everySlice = nPerGroup > 1;
		for (int s = 0; s < nPerGroup; s++) {
			flat[g][s] = isFlat(imp, acrossFrames ? 0 : g + 1, nPerGroup == 1 ? 0 : s + 1);
			everySlice = everySlice && flat[g][s];
		}
		if (everySlice) {
			// one note, not one per slice (a time-lapse with 50 empty slices per time step)
			// worded as for one time step when the whole time step holds one value (as ridge detection says it)
			boolean oneValue = nGroups > 1 && isFlat(imp, g + 1, 0);
			progress.notifyMessage("Task " + (task + 1) + "/" + tasks + ", channel " + channelID + ": "
					+ (oneValue ? "time step " + (g + 1) + " has the same value in every voxel"
							: "every slice" + (nGroups > 1 ? " of time step " + (g + 1) : acrossFrames ? " (in every time step)" : "")
									+ " has one value in all its voxels")
					+ " after preprocessing (no signal) - nothing was segmented there.", ProgressReporter.NOTIFICATION);
			continue;
		}
		for (int s = 0; s < nPerGroup; s++) {
			if (flat[g][s]) {
				progress.notifyMessage("Task " + (task + 1) + "/" + tasks + ", channel " + channelID + ": "
						+ (nPerGroup == 1 ? "time step " + (g + 1)
								: "slice " + (s + 1) + (nGroups > 1 ? " of time step " + (g + 1) : acrossFrames ? " (in every time step)" : ""))
						+ " has the same value in every voxel after preprocessing (no signal) - nothing was segmented there.",
						ProgressReporter.NOTIFICATION);
			}
		}
	}
	return flat;
}

/**
 * New in V0.2.1: set a channel of the output image to 0 (nothing segmented), in
 * one time step (1-based) or in all (0).
 */
private static void clearChannel(ImagePlus imp, int channel, int frame) {
	for (int t = (frame == 0 ? 1 : frame); t <= (frame == 0 ? imp.getNFrames() : frame); t++) {
		for (int s = 1; s <= imp.getNSlices(); s++) {
			ij.process.ImageProcessor ip = imp.getStack().getProcessor(imp.getStackIndex(channel, s, t));
			for (int i = 0; i < ip.getPixelCount(); i++)
				ip.setf(i, 0f);
		}
	}
}

/**
 *	2D median filter, per slice, in place.
 *
 *	ij.plugin.filter.RankFilters with MEDIAN. 2D per slice is sufficient: the noise being removed
 *	is per-pixel detector noise, which is not correlated in z, and a 3D median on a strongly anisotropic
 *	stack would mix voxels that are far apart in real space.
 */
private void applyMedianFilter(ImagePlus imp, double radius){
	ij.plugin.filter.RankFilters rf = new ij.plugin.filter.RankFilters();
	for(int s = 0; s < imp.getStackSize(); s++){
		if(keepAwake)	stayAwake();
		rf.rank(imp.getStack().getProcessor(s+1), radius, ij.plugin.filter.RankFilters.MEDIAN);
	}
}

/**
 * SPOT DETECTION (multi-scale DoG plus MaximumFinder), for punctate structures.
 *
 * Writes ONE VOXEL per detected spot, binary. A basal body needs no extent: only its centre is used
 * downstream, from which every reported value is derived, so a single voxel carries everything needed.
 *
 * Unlike ridge detection this does NOT need to promote the output image.
 */
private void segmentUsingSpotDetection(ImagePlus channelImp, ProgressReporter progress,
		ciliaQ_Prep_jnh.spot_detection.SpotSettings ss, ImagePlus writeImp, int channelWriteImp, boolean separateFrames,
		TextCollector tp1) throws Exception {
	
	/*	The difference-of-Gaussians filter spreads every NaN or infinite voxel over its kernel, and the maxima at the rims
	 *	of these areas look like spots: 3 % NaN in background gave 49 spots instead of 2. */
	if(CiliaQPrepStatistics.countNonFinite(channelImp) > 0)
		throw new SettingsRejectedException(nonFiniteMessage(channelImp, "Spot detection filters the channel with Gaussian"
				+ " kernels, which spread these voxels and make false spots next to them"));
	
	tp1.append("Spot detection for channel " + channelWriteImp);
	tp1.append(ss.report().replaceAll("\n$", ""));

	if(keepIntensities){
		// New in V0.2.1, as for ridge detection and expansion
		progress.notifyMessage("Channel " + channelWriteImp + ": spot detection writes one voxel of the maximum intensity per spot,"
				+ " so 'keep intensities' cannot apply to this channel and was ignored for it. Other channels are unaffected.",
				ProgressReporter.NOTIFICATION);
		tp1.append("	NOTE	keep-intensities ignored for this channel (one voxel per spot)");
	}
	
	String spotReject = ss.rejectionReason();
	if(spotReject != null) throw new SettingsRejectedException(spotReject);
	String vNote = ciliaQ_Prep_jnh.spot_detection.SpotDetector.voxelSizeNote(channelImp);
	if(vNote != null){
		progress.notifyMessage("Channel " + channelWriteImp + ": " + vNote, ProgressReporter.NOTIFICATION);
		tp1.append("	NOTE	" + vNote);
	}
	
	// Does the minimum spot contrast fit the channel? It is in pixel intensities, so it depends on the bit depth.
	// writeImp still has the input's bit depth here: label channels promote it only after the channel loop.
	ij.process.StackStatistics spotStats = new ij.process.StackStatistics(channelImp);
	String cNote = ciliaQ_Prep_jnh.spot_detection.SpotSettings.contrastNote(ss.sensitivity, writeImp.getBitDepth(),
			spotStats.min, spotStats.max, channelImp.getBitDepth() == 32);
	if(cNote != null){
		progress.notifyMessage("Channel " + channelWriteImp + ": " + cNote, ProgressReporter.NOTIFICATION);
		tp1.append("	NOTE	" + cNote);
	}
	
	/*	The automatic minimum spot intensity comes from all time steps together, unless "Threshold every time step
	 *	independently" is on, as the thresholds of the other methods. */
	boolean pooledMin = ss.autoMinIntensity && !separateFrames && channelImp.getNFrames() > 1;
	double minPooled = pooledMin ? ciliaQ_Prep_jnh.spot_detection.SpotDetector.autoMinIntensity(channelImp) : Double.NaN;
	
	double maxValue = Math.pow(2.0, writeImp.getBitDepth()) - 1.0;
	int totalSpots = 0, totalRejected = 0;
	for(int t = 0; t < channelImp.getNFrames(); t++){
		if(keepAwake) stayAwake();
		progress.updateBarText("Spot detection on channel " + channelWriteImp + ", frame " + (t+1) + " ...");
		ImagePlus selectedImp = getSelectedTimepoints(channelImp, t+1, t+1, false);
		ciliaQ_Prep_jnh.spot_detection.SpotDetector.Result r = pooledMin
				? ciliaQ_Prep_jnh.spot_detection.SpotDetector.detect(selectedImp, ss, minPooled)
				: ciliaQ_Prep_jnh.spot_detection.SpotDetector.detect(selectedImp, ss);
		/* Clear first: the output channel still holds the copied original intensities. */
		ciliaQ_Prep_jnh.spot_detection.SpotDetector.clearChannel(writeImp, channelWriteImp, t,
				selectedImp.getNSlices());
		ciliaQ_Prep_jnh.spot_detection.SpotDetector.writeSpots(r, writeImp, channelWriteImp, t, maxValue);
		totalSpots += r.spots.size();
		totalRejected += r.rejectedByIntensity;
		if(t == 0){
			tp1.append("	Minimum spot intensity used (" + (pooledMin ? "all time steps" : "frame 1") + ")	"
					+ df3.format(r.minIntensityUsed));
			tp1.append("	Spots before z-consolidation (frame 1)	" + r.beforeZConsolidation);
			tp1.append("	Spots after z-consolidation (frame 1)	" + r.spots.size());
			if(channelImp.getNFrames() > 1)	tp1.append("	Time step #	Minimum spot intensity used	Spots before z-consolidation	Spots after z-consolidation");
		}
		if(channelImp.getNFrames() > 1){
			tp1.append("	" + df0.format(t+1) + "	" + df3.format(r.minIntensityUsed) + "	" + r.beforeZConsolidation + "	" + r.spots.size());
		}
		selectedImp.changes = false;
		selectedImp.close();
	}
	tp1.append("	Spots detected (all frames)	" + totalSpots);
	tp1.append("	Spots rejected by minimum intensity	" + totalRejected);
	if(totalSpots == 0){
		progress.notifyMessage("Channel " + channelWriteImp + ": spot detection found NO spots."
				+ " Lower the minimum spot contrast, or check that the channel carries punctate signal.",
				ProgressReporter.NOTIFICATION);
	}
}

/**
 * The ridge seeds' sigma and thresholds for part of a channel (the whole stack, or one time step),
 * derived from its signal range as for ridge detection. Since part is always the channel itself, never the inverted
 * copy, the values for dark lines come from its dark side (median - p0.1), so ridge detection and the ridge seeds
 * report the same statistics for the same channel.
 *
 * New in V0.2.1
 * 
 * Values that cannot work are refused with a SettingsRejectedException:
 * 	- values that fail RidgeSettings.rejectionReason, with the MAD of part as the noise level;
 * 	- an upper threshold of about 0 (see the check in the code).
 * The caller decides what a refusal means: for the whole stack it refuses the channel, for one time step it leaves
 * that time step empty and the others are segmented.
 *
 * The derived values are written into rs and reported in one line: median, percentiles, MAD, the signal range and its
 * tiles, sigma and both thresholds. Since the line names the part it was derived for, e.g. "frame 3" or "all 50
 * frames", the user can see which values each time step got, e.g. why a dim or bleached time step found fewer seeds.
 * 
 *
 * @param rs	the seeds' ridge settings, a fresh copy from ExpansionSettings.toRidgeSettings(); the derived values
 * 				are written into it
 * @param part	the channel, or one time step of it
 * @param writeImp	the output image, whose raw channel decides which tiles are kept (tiles without a positive voxel
 * 					are left out)
 * @param channelWriteImp	the channel of writeImp that holds the raw channel
 * @param firstFrame	the time step of writeImp at which part starts (1-based)
 * @param what	the part as named in the report, e.g. "frame 1" or "all 50 frames"
 * @throws SettingsRejectedException	if the derived values cannot work, with the reason in the message
 */
private void deriveSeedRidge(ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs, ImagePlus part, ImagePlus writeImp,
		int channelWriteImp, int firstFrame, String what, TextCollector tp1) throws SettingsRejectedException {
	double [] st = CiliaQPrepStatistics.medianPercentilesMad(part);
	SignalRange sr = new SignalRange(part, writeImp, channelWriteImp, firstFrame, rs.darkLine);
	rs.deriveFromRange(sr.range);
	String reject = rs.rejectionReason(st [2]);
	if(reject != null) throw new SettingsRejectedException("Expansion seed detection: " + reject);

	// Near-zero upper threshold: the detector would trace noise and might not finish.
	// The MAD check above misses this on background-free data (MAD = 0), so we catch it before detection.
	if(rs.upperThreshold <= 1e-6){
		throw new SettingsRejectedException("Expansion seed detection: the derived upper threshold is ~0 ("
			+ String.format(java.util.Locale.US, "%.3g", rs.upperThreshold) + ", signal range " + df3.format(sr.range) + "),"
			+ " so seed detection was not run: the detector would trace noise and might not finish."
			+ " Raise 'contrast sensitivity', or check whether the channel carries filamentous signal.");
	}

	tp1.append("	Ridge seeds, derived for " + what + "	median " + df3.format(st [0])
		+ ", p99.9 " + df3.format(st [1]) + ", p0.1 " + df3.format(st [3]) + ", MAD " + df3.format(st [2])
		+ ", signal range (median of tiles) " + df3.format(sr.range) + " [" + sr.tileList(df3) + "]"
		+ ", sigma " + df3.format(rs.sigma) + ", upper " + df6.format(rs.upperThreshold)
		+ ", lower " + df6.format(rs.lowerThreshold)
		+ (rs.advancedOverride ? " (set by user)" : " (derived)"));
}

/** 
 * EXPANSION FROM SEEDS producing a LABEL image.
 * 
 * New in V0.2.1
 * 
 * ONE growth engine, and the seed source is the user's choice: ridge lines for filaments,
 * spot maxima for punctate structures, high-intensity cores as the fallback that needs no extra detector.
 *
 * Like ridge detection it RETURNS the image to use from here on (writing labels may require promoting
 * the output image) and it ignores keepIntensities, because a voxel cannot carry both its intensity and
 * its object ID. Both are reported rather than silently applied.
 *
 * TOUCHING objects separate, CROSSING objects do not and are left whole on purpose
 * by the minimum-piece guard. See SeededGrowth's class comment.
 */
private ImagePlus segmentUsingExpansion(ImagePlus channelImp, ProgressReporter progress,
		ciliaQ_Prep_jnh.expansion.ExpansionSettings es, ImagePlus writeImp, int channelWriteImp,
		int channelIndex, int channelArrayIndex, int task, TextCollector tp1) throws Exception {
	
	tp1.append("Expansion from seeds for channel " + channelWriteImp);
	tp1.append(es.report().replaceAll("\n$", ""));

	String warn = es.minPieceSizeWarning();
	if(warn != null){
		progress.notifyMessage("Channel " + channelWriteImp + ": " + warn, ProgressReporter.NOTIFICATION);
	}
	if(keepIntensities){
		progress.notifyMessage("Channel " + channelWriteImp + ": expansion writes a LABEL image, so"
				+ " 'keep intensities' cannot apply to this channel and was ignored for it."
				+ " Other channels are unaffected.", ProgressReporter.NOTIFICATION);
		tp1.append("	NOTE	keep-intensities ignored for this channel (label output)");
	}

	/*
	 * For ridge seeds of dark lines, the object extent and the seeds are found in
	 * an inverted copy of the channel, so dark objects are expanded from dark
	 * lines. The seeds' values are derived from the channel itself, from the dark
	 * side, as for ridge detection (expandFromSeeds).
	 */
	boolean seedDark = es.seedSource.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_RIDGE)
			&& es.toRidgeSettings().darkLine;
	
	if(seedDark && CiliaQPrepStatistics.countNonFinite(channelImp) > 0)
		// New in V0.2.1, as for ridge detection of dark lines
		throw new SettingsRejectedException(nonFiniteMessage(channelImp, "For dark-line ridge seeds the channel is inverted,"
				+ " and these voxels would hide every line"));
	if(es.seedSource.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_SPOT) && CiliaQPrepStatistics.countNonFinite(channelImp) > 0)
		// as for spot detection (segmentUsingSpotDetection)
		throw new SettingsRejectedException(nonFiniteMessage(channelImp, "Spot seeds are found with Gaussian filters, which"
				+ " spread these voxels and make false seeds next to them"));
	
	ImagePlus extentImp = channelImp;
	if (seedDark) {
		extentImp = invertedCopy(channelImp);
		tp1.append(
				"	NOTE	ridge seeds of dark lines: the object extent and the seeds come from an inverted copy of the channel"
						+ " (stack maximum - value); the seeds' values are derived from the channel's dark side, as for ridge detection");
	}
	/*
	 * The expansion itself is in expandFromSeeds, so the inverted
	 * copy is closed however it ends (a refused channel included).
	 */
	try {
		return expandFromSeeds(extentImp, channelImp, seedDark, progress, es, writeImp, channelWriteImp, channelIndex,
				channelArrayIndex, task, tp1);
	} finally {
		if (extentImp != channelImp) {
			extentImp.changes = false;
			extentImp.close();
		}
	}
}

/**
 * The expansion from seeds for one channel, called by segmentUsingExpansion (see there for the method).
 * It is a method of its own because segmentUsingExpansion makes an inverted copy of the channel for dark-line ridge
 * seeds and must close it however the expansion ends. Since this method runs inside a try there, a finally there
 * closes the copy, also when the channel is refused.
 * 
 * New in V0.2.1
 *
 * The object extent and the seeds are found in channelImp, while the ridge seeds' values come from origImp. For dark
 * lines this means:
 * 	- the extent and the seeds see bright objects, on the inverted copy;
 * 	- sigma and thresholds are derived from the channel's dark side, as for ridge detection, so both report the same
 * 	  statistics for the same channel.
 * In a batch with dark-line seeds, a refused channel therefore leaves no extra copy of the channel in memory.
 *
 * @param channelImp	the image the object extent and the seeds are found in (dark-line ridge seeds: the inverted copy)
 * @param origImp	the channel itself, from which the ridge seeds' values are derived (other seed sources: the same
 * 					image as channelImp)
 * @param seedDark	ridge seeds of dark lines
 * @param task	the task (image) index, for the notes on time steps without signal (flatParts)
 * @return writeImp; the labels are kept as pending and written after all channels are segmented
 */
private ImagePlus expandFromSeeds(ImagePlus channelImp, ImagePlus origImp, boolean seedDark, ProgressReporter progress,
		ciliaQ_Prep_jnh.expansion.ExpansionSettings es, ImagePlus writeImp, int channelWriteImp,
		int channelIndex, int channelArrayIndex, int task, TextCollector tp1) throws Exception {
	/*
	 * The two thresholds go through getThresholds, so they honour the SAME stack-processing choice
	 * (whole stack histogram / maximum projection / per slice) and the same separate-time-steps choice
	 * as every other method. Custom values bypass it, exactly as CUSTOM threshold does.
	 */
	int nFrames = channelImp.getNFrames();
	double invMax = seedDark ? stackMaximum(origImp) : Double.NaN;	// dark-line ridge seeds: the maximum of the inversion (invertedCopy)
	double [] lowThr;
	if(es.customValueForLowThreshold()){
		lowThr = new double [nFrames];
		/*	Dark-line ridge seeds: the extent is found in the inverted copy (stack maximum - value), but a threshold typed by
		 *	hand is a raw intensity, as the user reads it off the channel in Fiji. Since the copy keeps the voxels at or above
		 *	its threshold (SeededGrowth.mask: >=), the typed value is inverted the same way. The copy then keeps the voxels at
		 *	or above maximum - typed value, which are the channel's voxels at or below the typed value:
		 *		- dark-line seeds keep the voxels at or below the typed value;
		 *		- bright seeds keep the voxels at or above it, as CUSTOM threshold does;
		 *		- the typed value itself is kept in both.
		 */
		Arrays.fill(lowThr, seedDark ? invMax - es.customLowThr : es.customLowThr);
	}else{
		lowThr = getThresholds(channelImp,
				stackMethodForStackWideMethod(chosenStackMethods [channelArrayIndex]),
				es.lowThrAlgorithm, separateTimesteps [channelArrayIndex], progress);
	}
	double [] seedThr = null;
	if(es.seedSource.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_HIGH)){
		if(es.customValueForSeedThreshold()){
			seedThr = new double [nFrames];
			Arrays.fill(seedThr, es.customSeedThr);
		}else{
			seedThr = getThresholds(channelImp,
					stackMethodForStackWideMethod(chosenStackMethods [channelArrayIndex]),
					es.seedThrAlgorithm, separateTimesteps [channelArrayIndex], progress);
		}
	}
	
	/*	A time step with its own threshold but without signal gets no threshold (+Infinity) and stays empty, as with every
	 *	other threshold (flatParts): since the extent keeps the voxels at or above its threshold, a time step of one value
	 *	would otherwise become one object. Custom values have one per time step, so they are checked per time step too. */
	boolean [][] flatLow = flatParts(channelImp, lowThr.length, 1, channelWriteImp, task, progress);
	for(int t = 0; t < lowThr.length; t++){
		if(flatLow [t][0]) {
			lowThr [t] = Double.POSITIVE_INFINITY;
		}
	}

	/*	The seed cores are the voxels at or above the seed threshold, the extent those at or above its threshold: with a
	 *	seed threshold at or below the extent's, every voxel of the extent is a core, so every object is one seed and none
	 *	is split. Said once per channel, as for an inverted hysteresis pair (warnOnHysteresisThresholdOrder). */
	if(seedThr != null){
		String atOrBelow = "";
		int affected = 0;
		for(int t = 0; t < lowThr.length; t++){
			double s = seedThr [seedThr.length == 1 ? 0 : t];
			if(lowThr [t] != Double.POSITIVE_INFINITY && !(s > lowThr [t])){	// also NaN
				affected++;
				if(affected <= 3){
					atOrBelow += (atOrBelow.isEmpty() ? "" : ", ") + (lowThr.length > 1 ? "time step " + (t+1) + ": " : "")
						+ "seed " + df3.format(s) + " <= extent " + df3.format(lowThr [t]);
				}
			}
		}
		if(affected > 0){
			progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channelWriteImp
				+ ": the seed threshold is not above the extent threshold (" + atOrBelow
				+ (affected > 3 ? ", and " + (affected - 3) + " more time step(s)" : "") + "), so every voxel of the extent"
				+ " is a seed core and no object is split. Choose a stricter seed threshold.", ProgressReporter.NOTIFICATION);
		}
	}

	/*	The ridge seeds' sigma and thresholds come from the whole stack, as for ridge detection, unless "Threshold every
	 *	time step independently" is on. In that case each time step gets its own values, as the extent's thresholds do.
	 *	Since one set of values serves every time step, a dim or empty time step cannot refuse the image on its own.
	 *	The values always come from the channel itself (origImp), for dark lines from its dark side. Since ridge detection
	 *	derives them the same way, both report the same statistics for the same channel.
	 *	This way, a time-lapse in which a cilium leaves the field for a few time steps, or whose last time steps are
	 *	bleached, is still segmented with one consistent threshold.
	 */
	boolean seedRidge = es.seedSource.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_RIDGE);
	boolean seedPerFrame = separateTimesteps [channelArrayIndex] && nFrames > 1;
	ciliaQ_Prep_jnh.ridge_detection.RidgeSettings seedRs = null;
	if(seedRidge){
		/*	Written once per channel, before the time steps:
		 *		- the legend of the tile lists in the derived lines below;
		 *		- the share of NaN voxels (e.g. 0/0 after Divide by Background), which the line detector reads as 0;
		 *		- the z note, which depends on the settings and the stack, not on a time step.
		 *	Since these lines come before any time step can be refused, they appear even if time step 1 is refused, and
		 *	a time-lapse with 50 time steps gets them once, not 50 times.
		 */
		tp1.append("	Signal range tiles (legend)	" + SignalRange.TILE_LEGEND);
		noteNaN(origImp, "Channel " + channelWriteImp + ": ridge seeds", progress, tp1);
		if(!es.toRidgeSettings().advancedOverride) {
			noteSignalAtNoise(writeImp, channelWriteImp, seedDark, "Channel " + channelWriteImp + ": ridge seeds", progress, tp1);
		}			
		String zNote = ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.stackNote(origImp, es.toRidgeSettings());
		if(zNote != null){
			progress.notifyMessage("Channel " + channelWriteImp + ": ridge seeds: " + zNote, ProgressReporter.NOTIFICATION);
			tp1.append("	NOTE	ridge seeds: " + zNote);
		}
		if(!seedPerFrame){
			seedRs = es.toRidgeSettings();
			deriveSeedRidge(seedRs, origImp, writeImp, channelWriteImp, 1, nFrames == 1 ? "frame 1" : "all " + nFrames + " frames", tp1);
		}
	}
	double seedSpotMin = Double.NaN;	// the automatic minimum spot intensity of all time steps, when they are pooled
	if(es.seedSource.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_SPOT)){
		/*	As for spot detection, the automatic minimum spot intensity of the seeds comes from all time steps together,
		 *	unless "Threshold every time step independently" is on. */
		if(!seedPerFrame && nFrames > 1){
			seedSpotMin = ciliaQ_Prep_jnh.spot_detection.SpotDetector.autoMinIntensity(channelImp);
			tp1.append("	Spot seeds: minimum spot intensity (all time steps)	" + df3.format(seedSpotMin));
		}
		/*	Spot seeds blur z by the voxel size. Since a stack calibrated in pixels has none, it is blurred as if its voxels
		 *	were cubic, so the note says so, once per channel, as for spot detection. */
		String vNote = ciliaQ_Prep_jnh.spot_detection.SpotDetector.voxelSizeNote(channelImp);
		if(vNote != null){
			progress.notifyMessage("Channel " + channelWriteImp + ": spot seeds: " + vNote, ProgressReporter.NOTIFICATION);
			tp1.append("	NOTE	spot seeds: " + vNote);
		}
		// Does the seeds' minimum contrast fit the channel? Once per channel, as for spot detection.
		ij.process.StackStatistics seedStats = new ij.process.StackStatistics(channelImp);
		String cNote = ciliaQ_Prep_jnh.spot_detection.SpotSettings.contrastNote(es.spotSensitivity, writeImp.getBitDepth(),
				seedStats.min, seedStats.max, channelImp.getBitDepth() == 32);
		if(cNote != null){
			progress.notifyMessage("Channel " + channelWriteImp + ": spot seeds: " + cNote, ProgressReporter.NOTIFICATION);
			tp1.append("	NOTE	spot seeds: " + cNote);
		}
	}

	int [][] labelsPerFrame = new int [nFrames][];
	boolean [] extentHoldsAll = new boolean [nFrames];	// per time step: the extent holds every voxel (the note after them)
	int maxLabels = 0;
	for(int t = 0; t < nFrames; t++){
		if(keepAwake) stayAwake();
		progress.updateBarText("Expansion on channel " + channelWriteImp + ", frame " + (t+1) + " ...");
		ImagePlus selectedImp = getSelectedTimepoints(channelImp, t+1, t+1, false);
		int W = selectedImp.getWidth(), H = selectedImp.getHeight(), D = selectedImp.getStackSize();
		ciliaQ_Prep_jnh.expansion.SeededGrowth sg =
				new ciliaQ_Prep_jnh.expansion.SeededGrowth(W, H, D);

		double low = lowThr [lowThr.length == 1 ? 0 : t];
		if(low == Double.POSITIVE_INFINITY){
			// no signal in this time step (flatParts) or no voxel with a value: nothing is segmented there
			labelsPerFrame [t] = new int [W * H * D];
			if(nFrames > 1)	{
				tp1.append("	Frame " + (t+1));
			}
			tp1.append("		Threshold for the object extent	" + df3.format(low));
			tp1.append("		Objects in the label image	0");
			selectedImp.changes = false;
			selectedImp.close();
			continue;
		}
		boolean [] mask = sg.mask(selectedImp, low);
		if(zeroStaysBackground){
			/*	The third style: voxels of 0 after preprocessing stay background, as with every other threshold
			 *	(staysBackground). They pass only a threshold at or below 0, e.g. a custom value of 0. For dark-line ridge
			 *	seeds, the values are those of the channel, not of its inverted copy. */
			ImagePlus valueFrame = seedDark ? getSelectedTimepoints(origImp, t+1, t+1, false) : selectedImp;
			for(int z = 0; z < D; z++){
				ij.process.ImageProcessor plane = valueFrame.getStack().getProcessor(z+1);
				for(int i = 0; i < W * H; i++){
					if(staysBackground(plane.getf(i))) {
						mask [z * W * H + i] = false;
					}
				}
			}
			if(valueFrame != selectedImp){
				valueFrame.changes = false;
				valueFrame.close();
			}
		}

		extentHoldsAll [t] = !es.customValueForLowThreshold() && holdsEveryVoxel(mask, selectedImp);
		
		int [] seeds;
		if(seedRidge){
			ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs = seedRs;
			if(seedPerFrame){
				rs = es.toRidgeSettings();
				// Dark lines: the values come from this time step of the channel itself, not from the inverted copy searched below
				ImagePlus origFrame = seedDark ? getSelectedTimepoints(origImp, t+1, t+1, false) : selectedImp;
				try{
					deriveSeedRidge(rs, origFrame, writeImp, channelWriteImp, t+1, "frame " + (t+1), tp1);
				}catch(SettingsRejectedException e){
					/*	A time step whose values are refused stays empty; the other time steps are segmented and the image is
					 *	saved, as for a plane on which detection failed. Since the ERROR and the report line name the time
					 *	step and the reason, the user sees which time step is missing, e.g. one in which the cilia left the
					 *	field, without losing the rest of the time-lapse.
					 */
					progress.notifyMessage("Channel " + channelWriteImp + ", time step " + (t+1) + ": " + e.getMessage()
							+ " - this time step was not segmented (left empty); the other time steps were.", ProgressReporter.ERROR);
					tp1.append("	Frame " + (t+1) + "	NOT SEGMENTED: " + e.getMessage());
					labelsPerFrame [t] = new int [W * H * D];
					selectedImp.changes = false;
					selectedImp.close();
					continue;
				}finally{
					if(origFrame != selectedImp){
						// the extra frame for dark lines, needed only for the values
						origFrame.changes = false;
						origFrame.close();
					}
				}
			}
			if(seedDark){
				// the inverted copy holds bright lines, so detect them as bright; 
				// values above come from the channel's dark side
				rs = rs.copy();
				rs.darkLine = false;
			}

			ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.Result rr =
					ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.detect(selectedImp, rs, progress,
							"Channel " + channelWriteImp + ": ridge seeds" + (nFrames > 1 ? ", time step " + (t+1) : ""));
			if(rr.failedPlanes > 0){
				tp1.append("	Ridge seeds, frame " + (t+1) + ": ridge detection FAILED on " + rr.failedPlanes + " plane(s), counted as empty");
			}
			seeds = sg.seedsFromRidges(rr, mask);
		}else if(es.seedSource.equals(ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_SPOT)){
			ciliaQ_Prep_jnh.spot_detection.SpotSettings spotSet = es.toSpotSettings();
			if(!Double.isNaN(seedSpotMin)){
				spotSet.autoMinIntensity = false;
				spotSet.minIntensity = seedSpotMin;
			}
			String spotReject = spotSet.rejectionReason();
			if(spotReject != null) throw new SettingsRejectedException("Expansion seed detection: " + spotReject);
			seeds = sg.seedsFromSpots(selectedImp, mask, spotSet);
		}else{
			seeds = sg.seedsFromHighThreshold(selectedImp, mask,
					seedThr [seedThr.length == 1 ? 0 : t]);
		}

		ciliaQ_Prep_jnh.expansion.SeededGrowth.Result r =
				sg.grow(mask, seeds, es.minPieceSize, true);
		int nLab = sg.renumber(r.labels);
		labelsPerFrame [t] = r.labels;
		// New in V0.2.1: labelled voxels that are +Infinity in the channel, for the note in reportMaskMetrics
		if(infiniteVoxelCount != null && currentChannelIndex >= 0 && currentChannelIndex < infiniteVoxelCount.length){
			for(int z = 0; z < D; z++){
				ij.process.ImageProcessor plane = selectedImp.getStack().getProcessor(z+1);
				for(int i = 0; i < W * H; i++){
					if(r.labels [z * W * H + i] > 0 && plane.getf(i) == Float.POSITIVE_INFINITY) {
						infiniteVoxelCount [currentChannelIndex] ++;
					}
				}
			}
		}
		maxLabels = Math.max(maxLabels, nLab);

		if(nFrames > 1)		tp1.append("	Frame " + (t+1));
		/*	Dark-line ridge seeds: the threshold of the inverted copy as the channel's value (maximum - threshold), the value
		 *	that reproduces it as a custom value; the extent keeps the voxels at or below it. */
		tp1.append("		Threshold for the object extent	" + (seedDark && Double.isFinite(low)
				? df3.format(invMax - low) + "	(voxels at or below it are kept)" : df3.format(low)));
		if(seedThr != null)			tp1.append("		Seed threshold	" + df3.format(seedThr [seedThr.length == 1 ? 0 : t]));
		tp1.append("		Seeds	" + r.nSeeds);
		tp1.append("		Objects before splitting	" + r.nComponents);
		tp1.append("		Objects split	" + r.nSplit);
		tp1.append("		Splits undone by the minimum-size guard	" + r.nReverted);
		tp1.append("		Objects in the label image	" + nLab);
		/*
		 * Discarding is REPORTED, never silent: with the classic-hysteresis behaviour a low-mask
		 * component holding no seed is dropped, and a user must be able to see how much that was.
		 */
		if(r.nUnseeded > 0)
			tp1.append("		Objects discarded for containing no seed	" + r.nUnseeded
					+ "	(" + r.unseededVoxels + " voxels)");

		selectedImp.changes = false;
		selectedImp.close();
	}
	
	/*	An automatic threshold that lets every voxel of a time step pass (e.g. 0 on the full 16-bit histogram of a channel
	 *	with a zero background) puts every voxel into the extent, so the objects grow over the whole image. The plain
	 *	thresholds get a note on this (reportMaskMetrics, which leaves expansion out), so expansion gets one, once per
	 *	channel. The extent is counted, not the threshold compared with 0: 32-bit channels can hold negative values, and
	 *	for dark-line ridge seeds the extent is found on the inverted copy. Only time steps in which objects grew are
	 *	named: without a seed in it (e.g. a time step without signal in a pooled run), nothing grows over the extent. A
	 *	custom value of 0 is warned about before the run (validateSettings). */
	String floodedFrames = "";
	for(int t = 0; t < nFrames; t++){
		if(extentHoldsAll [t] && hasLabel(labelsPerFrame [t])){
			floodedFrames += (floodedFrames.isEmpty() ? "" : ", ") + (t+1);
		}
	}
	if(!floodedFrames.isEmpty()){
		String floodNote = "the automatic threshold for the object extent lets every voxel pass"
				+ (nFrames > 1 ? " in time step" + (floodedFrames.contains(",") ? "s " : " ") + floodedFrames : "")
				+ ", so the objects grow over the whole image. Try another method for the extent, or the 16-bit histogram"
				+ " off; with a background of 0, the style '" + intensityVariant [2] + "' keeps it out of the extent.";
		progress.notifyMessage("Channel " + channelWriteImp + ": " + floodNote, ProgressReporter.NOTIFICATION);
		tp1.append("	NOTE	" + floodNote);
	}
	
	tp1.append("	Objects in the label image (max over frames)	" + maxLabels);
	if(maxLabels == 0){
		// as for spot detection: an empty label channel is said, not only counted in the report
		progress.notifyMessage("Channel " + channelWriteImp + ": expansion from seeds found NO objects: no seed lies inside"
				+ " the object extent (the seed detection found none, or the threshold for the object extent leaves them out)."
				+ " The report lists the seeds and the threshold per time step.", ProgressReporter.NOTIFICATION);
	}
	tp1.append("	Labels will be written after all channels are segmented (bit depth decided then)");

	pendingExpansionLabels [channelIndex] = labelsPerFrame;
	pendingExpansionChannel [channelIndex] = channelWriteImp;
	pendingExpansionMax [channelIndex] = maxLabels;
	return writeImp;
}

/** @return true if mask holds every voxel of the time step imp that has a value: NaN voxels pass no threshold, so they
 *  are left out (e.g. 0/0 after Divide by Background). The mask is in the order of the voxels, slice by slice.
 *  New in V0.2.1 */
private static boolean holdsEveryVoxel(boolean [] mask, ImagePlus imp){
	int n = imp.getWidth() * imp.getHeight();
	for(int z = 0; z < imp.getStackSize(); z++){
		ij.process.ImageProcessor plane = imp.getStack().getProcessor(z+1);
		for(int i = 0; i < n; i++){
			if(!mask [z * n + i] && !Float.isNaN(plane.getf(i)))	return false;
		}
	}
	return true;
}

/** @return true if labels holds a label (a value above 0). New in V0.2.1 */
private static boolean hasLabel(int [] labels){
	for(int i = 0; i < labels.length; i++){
		if(labels [i] > 0)	return true;
	}
	return false;
}

/**
 * Derive the detector values of rs from a signal range and refuse values that cannot work.
 * Shared by the whole stack and the time steps of ridge detection.
 */
private void deriveRidgeOrRefuse(ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs, SignalRange sr, double median,
		double mad) throws SettingsRejectedException {
	rs.deriveFromRange(sr.range);
	String reject = rs.rejectionReason(mad);
	if(reject != null) throw new SettingsRejectedException(reject);
	
	// Additional check: near-zero upper threshold means the detector will trace noise and can hang. The
	// MAD guard above misses this on background-free data (MAD = 0), so we catch it here, before detection.
	if(rs.upperThreshold <= 1e-6){
		throw new SettingsRejectedException("ridge detection: the derived upper threshold is ~0 for this channel "
				+ "(median " + df3.format(median) + ", MAD " + df3.format(mad) + ", signal range " + df3.format(sr.range) + "), "
				+ "so ridge detection was not run: the detector would trace noise and might not finish. "
				+ "Raise 'contrast sensitivity', or check whether the channel carries filamentous signal.");
	}
}

/**
 * New in V0.2.1: the largest value of an image (all planes; NaN left out), the maximum of invertedCopy.
 */
private static double stackMaximum(ImagePlus imp){
	double max = -Double.MAX_VALUE;
	for (int s = 1; s <= imp.getStackSize(); s++) {
		ij.process.ImageProcessor p = imp.getStack().getProcessor(s);
		for (int i = 0; i < p.getPixelCount(); i++)
			if (p.getf(i) > max)
				max = p.getf(i); // NaN is never > max
	}
	return max;
}

/**
 * The error for a method that cannot work on a channel with NaN/Infinite voxels (CiliaQPrepStatistics.countNonFinite): FRACTION and
 * PHANSALKAR, whose threshold would become infinite or not a number, dark lines, whose inverted copy would be
 * blank, spot detection and spot seeds, whose filters spread them into false spots, and Canny 3D, whose edges they
 * break. The third segmentation style does not help here, since it acts only when the threshold is applied.
 * 
 * New in V0.2.1
 */
private static String nonFiniteMessage(ImagePlus imp, String why){
	return CiliaQPrepStatistics.countNonFinite(imp) + " voxels are not a number or infinite after preprocessing (e.g. 0/0 or x/0 after Divide by"
			+ " Background, where the background is 0). " + why + ". If the input image (32-bit) has them already, you can try to remove them"
			+ " before processing in CiliaQ Preparator (FIJI: Process > Noise > Remove NaNs...). If they come from Divide by Background processing,"
			+ " try other preprocessing, e.g. Subtract Background.";
}

/**
 * A copy of a single-channel image with its intensities inverted, so dark lines become bright lines:
 * - Stack maximum - value for every voxel, zero areas included.
 * - For dark lines the maximum is the counterpart of 0 for bright lines.
 * - NaN stays NaN.
 * - The stack maximum rather than the type maximum: the brightest voxel becomes 0
 *   and the darkest maximum - minimum, so the inverted values keep the spread of the original
 *   and fit its type.
 *   
 * New in V0.2.1
 */
private static ImagePlus invertedCopy(ImagePlus imp){
	ImagePlus inv = imp.duplicate();
	double max = stackMaximum(imp);
	for(int s = 1; s <= inv.getStackSize(); s++){
		ij.process.ImageProcessor p = inv.getStack().getProcessor(s);
		for(int i = 0; i < p.getPixelCount(); i++){
			float v = p.getf(i);
			if(v == v)	p.setf(i, (float)(max - v));	// v == v: not NaN
		}
	}
	return inv;
}

/**
 * A note when a channel has NaN voxels (only 32-bit can, e.g. 0/0 after Divide by Background), once per
 * channel: the statistics leave them out and the line detector reads them as 0 (RidgeSegmenter.withoutNonFinite).
 */
private void noteNaN(ImagePlus imp, String who, ProgressReporter progress, TextCollector tp1){
	long nNaN = ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.countNaN(imp);
	if(nNaN == 0)	return;
	String note = df3.format(100.0 * nNaN / ((double) imp.getWidth() * imp.getHeight() * imp.getStackSize()))
			+ " % of the voxels are NaN (e.g. 0/0 after Divide by Background); the line detector reads them as 0";
	progress.notifyMessage(who + ": " + note, ProgressReporter.NOTIFICATION);
	tp1.append("	NOTE	" + note);
}

/**
 * A warning when the raw signal of a channel hardly rises above its noise, once per channel, before ridge detection or
 * the ridge seeds derive their thresholds from it. The ratio and its parts go into the report in every case.
 *
 * Why: thresholds derived from such a channel follow its noise, and the detector traces noise: on a channel without
 * signal of 2160 x 2160 x 5 voxels it takes about 20 minutes and finds only noise. A warning, not a refusal: the ratio
 * does not know the sensitivity, and a channel with a few filaments on a clean background can have the same ratio,
 * while its derived thresholds still work at a high sensitivity.
 *
 * @param raw		the image holding the unprocessed values (the output image, before this channel is written)
 * @param channel	the channel in raw (1-based)
 * @param darkLine	dark lines: the range below the median
 * @param who		the start of the message, e.g. "Channel 2" or "Channel 2: ridge seeds"
 */
private void noteSignalAtNoise(ImagePlus raw, int channel, boolean darkLine, String who,
		ProgressReporter progress,
		TextCollector tp1){
	double [] sn = CiliaQPrepStatistics.rawSignalToNoise(raw, channel, darkLine);
	
	if(!(sn [2] > 0.0)){
		tp1.append("	Raw signal range / noise	not measurable (no noise in the raw channel, e.g. a zero background)");
		return;
	}
	
	tp1.append("	Raw signal range / noise	" + df3.format(sn [0]) + " (signal range " + df3.format(sn [1])
			+ ", noise " + df3.format(sn [2]) + ")");
	
	if(sn [0] >= MIN_SIGNAL_TO_NOISE) {
		return;
	}
	
	String note = "the raw signal range is only " + df3.format(sn [0]) + " times the noise (below "
			+ df3.format(MIN_SIGNAL_TO_NOISE) + "), so the thresholds derived from it may follow the noise: detection may take"
			+ " very long and find only noise. If this channel holds cilia, consider setting the upper and lower threshold"
			+ " yourself ('Show advanced settings') or otherwise leave the channel out.";
	progress.notifyMessage(who + ": " + note, ProgressReporter.NOTIFICATION);
	tp1.append("	NOTE	" + note);
}


/**
 * RIDGE DETECTION (Steger line detector) producing a LABEL image.
 *
 * Differs from the other segmentUsing* methods in two ways, both unavoidable:
 *  - it RETURNS the image to use from here on, because writing labels may require promoting the output
 *    image to a deeper bit depth, and the caller must pick up the promoted reference;
 *  - it ignores keepIntensities, because a voxel cannot carry both its intensity and its object ID.
 *    That is reported rather than silently applied.
 *
 * The thresholds are derived HERE, from the signal range of the channel (CiliaQPrepStatistics.SignalRange), and
 * not in the settings dialog: a dialog listener never fires in macro or headless mode, so deriving there would give
 * every macro and headless run unconverted defaults.
 */
private ImagePlus segmentUsingRidgeDetection(ImagePlus channelImp, ProgressReporter progress,
		ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs, ImagePlus writeImp, int channelWriteImp,
		int channelIndex, TextCollector tp1) throws Exception {

	/*	Derive into a copy, so this image never changes the stored settings. */
	rs = rs.copy();
	
	if(rs.darkLine && CiliaQPrepStatistics.countNonFinite(channelImp) > 0) {
		// See nonFiniteMessage
		throw new SettingsRejectedException(nonFiniteMessage(channelImp, "For dark lines the channel is inverted,"
				+ " and these voxels would hide every line"));
	}		
	
	/*	The channel's header and the NaN note come first, before the values are derived. Since a refusal stops the
	 *	channel at the derivation, the note must already be written by then: a channel of mostly NaN voxels, e.g. after
	 *	Divide by Background on an empty background, then shows its share of NaN under its own header, which explains
	 *	the refusal. The ridge seeds write the note at the same point. */
	tp1.append("Ridge detection for channel " + channelWriteImp);
	noteNaN(channelImp, "Channel " + channelWriteImp, progress, tp1);
	if(!rs.advancedOverride) {
		noteSignalAtNoise(writeImp, channelWriteImp, rs.darkLine, "Channel " + channelWriteImp, progress, tp1);
	}
	
	/*	With "Threshold every time step independently", every time step gets statistics and thresholds of its own, in the
	 *	loop below; otherwise one set serves the whole stack. */
	boolean perFrame = separateTimesteps [channelIndex] && channelImp.getNFrames() > 1;
	SignalRange sr = null;
	if(!perFrame){
		/*
		 * Stack-wide statistics, computed ONCE: the median, percentiles and MAD for the report and the noise check, and
		 * the signal range below, whose tiles run through all planes. On example images, deriving them per slice made
		 * line counts vary by two orders of magnitude between adjacent planes. Since adjacent planes hold nearly the same
		 * structure, this variation is threshold inconsistency rather than structure, and it breaks z-linking.
		 */
		double [] st = CiliaQPrepStatistics.medianPercentilesMad(channelImp);
		double median = st [0], p999 = st [1], mad = st [2], p001 = st [3];

		/*	The range comes from tiles (median of the whole stack, a 3x3 grid and the shifted grid), not from the
		 *	whole stack alone, so one bright artefact or a cilium that fills a small image cannot move it. See SignalRange. */
		sr = new SignalRange(channelImp, writeImp, channelWriteImp, 1, rs.darkLine);
		deriveRidgeOrRefuse(rs, sr, median, mad);

		tp1.append("	Channel median	" + df3.format(median));
		tp1.append("	Channel p0.1	" + df3.format(p001));
		tp1.append("	Channel p99.9	" + df3.format(p999));
		tp1.append("	Channel MAD	" + df3.format(mad));
		tp1.append("	Signal range (median of tiles)	" + df3.format(sr.range));
	}else{
		tp1.append("	Statistics and thresholds	per time step (Threshold every time step independently), see the lines per frame below");
	}
	tp1.append("	Signal range tiles (legend)	" + SignalRange.TILE_LEGEND);
	if(!perFrame)	tp1.append("	Signal range per tile	" + sr.tileList(df3));
	tp1.append(rs.report().replaceAll("\n$", ""));

	if(keepIntensities){
		progress.notifyMessage("Channel " + channelWriteImp + ": ridge detection writes a LABEL image, so"
				+ " 'keep intensities' cannot apply to this channel and was ignored for it."
				+ " Other channels are unaffected.", ProgressReporter.NOTIFICATION);
		tp1.append("	NOTE	keep-intensities ignored for this channel (label output)");
	}

	String zNote = ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.stackNote(channelImp, rs);
	if(zNote != null){
		progress.notifyMessage("Channel " + channelWriteImp + ": " + zNote, ProgressReporter.NOTIFICATION);
		tp1.append("	NOTE	" + zNote);
	}
	
	/*
	 * Detect every timepoint into scratch arrays FIRST, so the required bit depth is known before
	 * anything is written. Mirrors how the rest of the plugin computes before it writes.
	 */
	ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.Result [] res =
			new ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.Result [channelImp.getNFrames()];
	int maxObjects = 0;
	boolean anyWrapped = false;
	
	// planes on which the detector failed, over all frames
	int failedPlanes = 0;
	int flatFrames = 0;	// time steps without signal, each noted
		
	/*	Dark lines are detected as bright lines on an inverted copy of the channel.
	 *	On the inverted copy everything runs as for bright lines. The thresholds stay those
	 *	derived on the channel itself from the dark side (median - p0.1), the same contrast.*/
	ImagePlus detectImp = rs.darkLine ? invertedCopy(channelImp) : channelImp;
	try{
		for(int t = 0; t < channelImp.getNFrames(); t++){
			if(keepAwake) stayAwake();
			progress.updateBarText("Ridge detection on channel " + channelWriteImp + ", frame " + (t+1) + " ...");
			ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rsT = rs;
			if(perFrame){	// The statistics and thresholds of this time step alone
				if(isFlat(channelImp, t+1, 0)){
					/*	A time step without signal stays empty with a note, as with every other method (flatParts); no
					 *	threshold can be derived there, which is not an error of the image. */
					progress.notifyMessage("Channel " + channelWriteImp + ": time step " + (t+1) + " has the same value in every voxel"
							+ " after preprocessing (no signal) - nothing was segmented there.", ProgressReporter.NOTIFICATION);
					tp1.append("	Frame " + (t+1) + "	NOT SEGMENTED: no signal (the same value in every voxel)");
					flatFrames++;
					res [t] = ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.Result.empty(channelImp.getWidth(), channelImp.getHeight(),
							channelImp.getNSlices());
					continue;
				}
				ImagePlus frameImp = getSelectedTimepoints(channelImp, t+1, t+1, false);
				double [] stT = CiliaQPrepStatistics.medianPercentilesMad(frameImp);
				SignalRange srT = new SignalRange(frameImp, writeImp, channelWriteImp, t+1, rs.darkLine);
				frameImp.changes = false;
				frameImp.close();
				rsT = rs.copy();
				try{
					deriveRidgeOrRefuse(rsT, srT, stT [0], stT [2]);
				}catch(SettingsRejectedException e){
					/*	A time step whose values are refused stays empty, the other time steps
					 *	are segmented and the image is saved, as for a failed plane. */
					progress.notifyMessage("Channel " + channelWriteImp + ", time step " + (t+1) + ": " + e.getMessage()
							+ " - this time step was not segmented (left empty); the other time steps were.", ProgressReporter.ERROR);
					tp1.append("	Frame " + (t+1) + "	NOT SEGMENTED: " + e.getMessage());
					res [t] = ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.Result.empty(channelImp.getWidth(), channelImp.getHeight(),
							channelImp.getNSlices());
					continue;
				}
				tp1.append("	Frame " + (t+1) + "	median " + df3.format(stT [0]) + ", p99.9 " + df3.format(stT [1])
						+ ", p0.1 " + df3.format(stT [3]) + ", MAD " + df3.format(stT [2])
						+ ", signal range (median of tiles) " + df3.format(srT.range) + " [" + srT.tileList(df3) + "]"
						+ ", sigma " + df3.format(rsT.sigma) + ", upper " + df6.format(rsT.upperThreshold)
						+ ", lower " + df6.format(rsT.lowerThreshold) + (rsT.advancedOverride ? " (set by user)" : " (derived)"));
			}
			if(rsT.darkLine){	//The inverted copy holds bright lines
				rsT = rsT.copy();
				rsT.darkLine = false;
			}
			ImagePlus selectedImp = getSelectedTimepoints(detectImp, t+1, t+1, false);
			res [t] = ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.detect(selectedImp, rsT, progress,
				"Channel " + channelWriteImp + (channelImp.getNFrames() > 1 ? ", time step " + (t+1) : ""));
			maxObjects = Math.max(maxObjects, res [t].nObjects);
			anyWrapped = anyWrapped || res [t].wrapped;
			failedPlanes += res [t].failedPlanes;
			selectedImp.changes = false;
			selectedImp.close();
		}
	}finally{
		if(detectImp != channelImp){
			detectImp.changes = false;
			detectImp.close();
		}
	}
	tp1.append("	Detected filaments (max over frames)	" + maxObjects);
	if(maxObjects == 0 && flatFrames < channelImp.getNFrames()){
		// as for spot detection: an empty label channel is notified about, not only counted in the report;
		// except when every time step had no signal, since then each got its note
		progress.notifyMessage("Channel " + channelWriteImp + ": ridge detection found NO filaments. Check the contrast"
				+ " sensitivity (higher = stricter, so a lower one finds more), the minimum and maximum filament length, and"
				+ " that the channel carries filaments.", ProgressReporter.NOTIFICATION);
	}
	if(failedPlanes > 0){
		tp1.append("	Planes where ridge detection FAILED (counted as empty)	" + failedPlanes);
	}
	if(anyWrapped){
		progress.notifyMessage("Channel " + channelWriteImp + ": more than " 
				+ ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.MAX_LABEL
				+ " objects - label numbering wrapped, so some labels are DUPLICATED.",
				ProgressReporter.NOTIFICATION);
	}

	/*
	 * DO NOT promote or write here. Both are deferred to finishPendingLabels(), called once after
	 * every channel has been segmented. See finishPendingLabels() for why.
	 */
	tp1.append("	Labels will be written after all channels are segmented (bit depth decided then)");
	pendingRidgeLabels [channelIndex] = res;
	pendingRidgeChannel [channelIndex] = channelWriteImp;
	return writeImp;
}

/**
 * Apply ONE promotion for all ridge channels, then write every stashed label set, then set the LUTs.
 *
 * Called once, after the whole channel loop. This is what makes promotion safe: it cannot discard work
 * or display state belonging to another channel, because nothing has been written yet and no other
 * channel is processed afterwards.
 *
 * @return the image to use from here on, promoted if any channel needed it.
 */
private ImagePlus finishPendingLabels(ImagePlus writeImp, ProgressReporter progress,
		TextCollector tp1){
	/*
	 * BOTH label-producing methods (RIDGE DETECTION, EXPANSION from seeds) are finished here, in ONE
	 * pass, because the bit depth has to be decided from the largest label count across all of them.
	 * Finishing them separately would promote twice, and the second promotion would replace the
	 * ImagePlus that the first had already written labels into.
	 */
	int maxObjectsAll = 0;
	boolean any = false;
	if(pendingRidgeLabels != null){
		for(int i = 0; i < pendingRidgeLabels.length; i++){
			if(pendingRidgeLabels [i] == null) continue;
			any = true;
			for(int t = 0; t < pendingRidgeLabels [i].length; t++){
				maxObjectsAll = Math.max(maxObjectsAll, pendingRidgeLabels [i][t].nObjects);
			}
		}
	}
	if(pendingExpansionLabels != null){
		for(int i = 0; i < pendingExpansionLabels.length; i++){
			if(pendingExpansionLabels [i] == null) continue;
			any = true;
			maxObjectsAll = Math.max(maxObjectsAll, pendingExpansionMax [i]);
		}
	}
	if(!any) return writeImp;

	int needed = Math.max(writeImp.getBitDepth(),
			ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.requiredBitDepth(maxObjectsAll));
	if(needed > writeImp.getBitDepth()){
		progress.updateBarText("Promoting output image to " + needed + "-bit to fit "
				+ maxObjectsAll + " labels ...");
		boolean valueKept = false;	// a segmented channel that is not labels: binary (that style) or spot detection
		for(int c = 0; c < chosenAlgorithms.length; c++){
			if(!RIDGE_DETECTION.equals(chosenAlgorithms [c]) && !EXPANSION_SEEDS.equals(chosenAlgorithms [c])
					&& (!keepIntensities || SPOT_DETECTION.equals(chosenAlgorithms [c])))	valueKept = true;
		}
		tp1.append("Output image promoted from " + writeImp.getBitDepth() + "-bit to " + needed
				+ "-bit (once, for all label-producing channels)"
				+ (valueKept ? "; binary and spot channels keep their value (" + df0.format(Math.pow(2.0, writeImp.getBitDepth()) - 1)
						+ "), which is no longer the image's maximum" : ""));
		writeImp = ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.promoteKeepingValues(writeImp, needed);
	}else{
		tp1.append("Output image bit depth unchanged (" + writeImp.getBitDepth() + "-bit)");
	}

	if(pendingRidgeLabels != null){
		for(int i = 0; i < pendingRidgeLabels.length; i++){
			if(pendingRidgeLabels [i] == null) continue;
			int chMax = 0;
			for(int t = 0; t < pendingRidgeLabels [i].length; t++){
				if(keepAwake) stayAwake();
				ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.writeLabels(
						pendingRidgeLabels [i][t], writeImp, pendingRidgeChannel [i], t);
				chMax = Math.max(chMax, pendingRidgeLabels [i][t].nObjects);
			}
			ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.applyGlasbeyLut(
					writeImp, pendingRidgeChannel [i]);
			// Stretch display to 0..nLabels so the Glasbey colours are visible (labels 1..N would
			// otherwise sit near-black against the full bit-depth range). Display only; values untouched.
			writeImp.setC(pendingRidgeChannel [i]);
			writeImp.setDisplayRange(0, Math.max(1, chMax));
		}
	}
	if(pendingExpansionLabels != null){
		for(int i = 0; i < pendingExpansionLabels.length; i++){
			if(pendingExpansionLabels [i] == null) continue;
			for(int t = 0; t < pendingExpansionLabels [i].length; t++){
				if(keepAwake) stayAwake();
				ciliaQ_Prep_jnh.expansion.SeededGrowth.writeLabels(pendingExpansionLabels [i][t],
						writeImp.getWidth(), writeImp.getHeight(), writeImp.getNSlices(),
						writeImp, pendingExpansionChannel [i], t);
			}
			ciliaQ_Prep_jnh.ridge_detection.RidgeSegmenter.applyGlasbeyLut(
					writeImp, pendingExpansionChannel [i]);
			writeImp.setC(pendingExpansionChannel [i]);
			writeImp.setDisplayRange(0, Math.max(1, pendingExpansionMax [i]));
		}
	}
	return writeImp;
}

/** @return the 3D ImageJ Suite (mcib3d) version from its JAR manifest, else the jar filename, else
 *  "unknown". Used by Canny 3D and Hysteresis thresholding, whose results can change between suite
 *  versions. Provenance only - never fails a run. */
private static String mcib3dVersion(){
	try {
		Class<?> c = Class.forName("mcib3d.image3d.ImageInt");
		Package p = c.getPackage();
		if(p != null && p.getImplementationVersion() != null)
			return p.getImplementationVersion();
		java.net.URL loc = c.getProtectionDomain().getCodeSource().getLocation();
		if(loc != null)
			return new java.io.File(loc.toURI()).getName();	// e.g. "mcib3d-core-4.1.5.jar"
	} catch(Throwable t){ /* not installed or inaccessible - provenance only */ }
	return "unknown";
}

/**
 *	Segment image using CANNY 3D method
 *
 *	@param separateFrames	"Threshold every time step independently"
 *	@param tp1	the report: the low and the high threshold, once for all time steps when pooled, otherwise per time step
 * */
private void segmentUsingCanny3D(ImagePlus channelImp, ProgressReporter progress, ProcessSettings settings, ImagePlus writeImp, int channelWriteImp,
		boolean separateFrames, TextCollector tp1){
	ImagePlus selectedImp;
	int indexSelected, indexWriteImp, indexChannelImp;
	double maxValue = Math.pow(2.0, writeImp.getBitDepth()) - 1;
	
	/*	New in V0.2.1: without "Threshold every time step independently", the thresholds come from the edges of all time
	 *	steps together, as the other methods pool theirs. So the edges of every time step are computed first and kept in
	 *	memory until the thresholds are known (32-bit, 4 bytes per voxel of the channel). With two custom thresholds
	 *	nothing is determined, so every time step is processed on its own. */
	int nFrames = channelImp.getNFrames();
	boolean pooled = cannyPools(channelImp, settings, separateFrames);
	ImagePlus [] edges = new ImagePlus [pooled ? nFrames : 0];
	double [] pooledThr = null;
	tp1.append("	The thresholds apply to the edges (3D Edge and Symmetry Filter), not to the intensities");
	tp1.append("	Time step #	Low Threshold	High Threshold");
	if(pooled){
		try{
			ImageStack allEdges = null;
			for(int t = 0; t < nFrames; t++){
				if(keepAwake) {
					stayAwake();
				}
				edges [t] = ciliaQ_Prep_jnh.canny3d_thresholder.Processing.edges(getSelectedTimepoints(channelImp, t+1, t+1, false),
						settings, progress);
				if(allEdges == null)	allEdges = new ImageStack(edges [t].getWidth(), edges [t].getHeight());
				for(int s = 1; s <= edges [t].getStackSize(); s++){
					allEdges.addSlice(edges [t].getStack().getProcessor(s));	// the same pixels, no copy
				}
				progress.addToBar(0.4/(double)(nFrames));
			}
			pooledThr = ciliaQ_Prep_jnh.canny3d_thresholder.Processing.thresholds(new ImagePlus("edges of all time steps", allEdges),
					settings);
			tp1.append("	All timesteps:	" + df6.format(pooledThr [0]) + "	" + df6.format(pooledThr [1]));
		}catch(Throwable e){
			closeImages(edges);
			throw e;
		}
	}
	
	for(int t = 0; t < nFrames; t++){
		if(keepAwake) {
			stayAwake();
		}
		
		if(pooled){
			ImagePlus frameEdges = edges [t];
			edges [t] = null;	// binarize closes them, also after an error
			try{
				selectedImp = ciliaQ_Prep_jnh.canny3d_thresholder.Processing.binarize(frameEdges, pooledThr [0], pooledThr [1], progress);
			}catch(Throwable e){
				closeImages(edges);	// those of the time steps after this one
				throw e;
			}
		}else{
			/*
			 * Extract single time point and
			 * */
			selectedImp = getSelectedTimepoints(channelImp, t+1, t+1, false);
			
			if(keepAwake) {
				stayAwake();
			}
			
			/*
			 * Convert using the Canny 3D plugin by S. Rassmann:
			 * https://github.com/sRassmann/canny3d-thresholder, v0.1.0
			 * For details see ciliaQ_Prep_jnh.canny3d_thresholder.Processing
			 * */
			double [] thr = new double [2];
			selectedImp = ciliaQ_Prep_jnh.canny3d_thresholder.Processing.doProcessing(selectedImp, settings, progress, thr);
			tp1.append("	" + df0.format(t+1) + "	" + df6.format(thr [0]) + "	" + df6.format(thr [1]));
		}
		
		/*
		 * Write back to image
		 * */		
		for(int s = 0; s < selectedImp.getNSlices(); s++){
			if(keepAwake) {
				stayAwake();
			}
			indexSelected = selectedImp.getStackIndex(1, s+1, 1)-1;
			indexWriteImp = writeImp.getStackIndex(channelWriteImp, s+1, t+1)-1;
			indexChannelImp = channelImp.getStackIndex(1, s+1, t+1)-1;
			for(int x = 0; x < selectedImp.getWidth(); x++){
				for(int y = 0; y < selectedImp.getHeight(); y++){
					if(selectedImp.getStack().getVoxel(x, y, indexSelected) == 0.0
							|| staysBackground(channelImp, x, y, indexChannelImp)){
						writeImp.getStack().setVoxel(x, y, indexWriteImp, 0.0);
					}else{
						/*	New V0.2.1: counted here so that the zero-intensity loss warning
						 *	fires for CANNY 3D. Infinite voxels do not reach it: CANNY 3D refuses a channel that has them. */

						countSegmentedVoxel(writeImp, x, y, indexWriteImp, channelImp.getStack().getVoxel(x, y, indexChannelImp));
						if(!keepIntensities){
							writeImp.getStack().setVoxel(x, y, indexWriteImp, maxValue);
						}
					}
				}
			}
		}
		
		selectedImp.changes = false;
		selectedImp.close();
		System.gc();
		progress.addToBar((pooled ? 0.4 : 0.8)/(double)(nFrames));
	}
}

/** @return true if CANNY 3D determines its thresholds on the edges of all time steps together: without "Threshold every
 *  time step independently", on more than one time step, unless both thresholds are custom. New in V0.2.1 */
private static boolean cannyPools(ImagePlus channelImp, ProcessSettings settings, boolean separateFrames){
	return !separateFrames && channelImp.getNFrames() > 1
			&& !(settings.customValueForLowThreshold() && settings.customValueForHighThreshold());
}

/**
 * Pooled CANNY 3D keeps the edges of every time step in memory (32-bit) until its thresholds are known. An
 * OutOfMemoryError there is an Error, which ends the whole batch, so an image whose edges would not fit is refused
 * before, with what to do. The need: 4 bytes per voxel of the channel for the edges, and about 16 per voxel of one
 * time step for its filtering (the gradients in x, y and z, the edges, the blurred copy).
 * Measured on a 512 x 512 x 16 slices x 12 time steps channel: it ran with 269 MB free and ran out of memory with
 * about 242 MB; this estimate gives 256 MB. So it is compared with the free memory itself, without a margin, which
 * would refuse images that fit.
 * 
 * New in V0.2.1
 * 
 * @return why the image cannot be processed, or null if it fits
 */
private static String cannyMemoryProblem(ImagePlus channelImp){
	long frameVoxels = (long) channelImp.getWidth() * channelImp.getHeight() * channelImp.getNSlices();
	return cannyMemoryProblem(4L * frameVoxels * channelImp.getNFrames() + 16L * frameVoxels);
}

/** As cannyMemoryProblem(ImagePlus), for a need in bytes. New in V0.2.1 */
static String cannyMemoryProblem(long needed){
	System.gc();
	long free = IJ.maxMemory() - IJ.currentMemory();
	if(needed <= free)	return null;
	return "CANNY 3D pools its thresholds over the time steps and needs about " + (needed >> 20) + " MB for the edges of"
			+ " all of them, but only about " + (free >> 20) + " MB are free. Tick 'Threshold every time step independently'"
			+ " (each time step on its own), or give Fiji more memory (Edit > Options > Memory & Threads).";
}

/** Closes the images that are not null, without asking to save them. New in V0.2.1 */
private static void closeImages(ImagePlus [] imps){
	for(int i = 0; i < imps.length; i++){
		if(imps [i] != null){
			imps [i].changes = false;
			imps [i].close();
			imps [i] = null;
		}
	}
}

/**
 *	Segment image using Hysteresis threshold
 * */
private void segmentUsingHysteresis(ImagePlus channelImp, ProgressReporter progress, double thresholds [][], ImagePlus writeImp, int channelWriteImp){
	ImagePlus selectedImp;
	int indexSelected, indexWriteImp, indexChannelImp;
	double maxValue = Math.pow(2.0, writeImp.getBitDepth()) - 1;
	for(int t = 0; t < channelImp.getNFrames(); t++){
		if(keepAwake) {
			stayAwake();
		}
		
		/*
		 * Extract single time point and 
		 * */
		selectedImp = getSelectedTimepoints(channelImp, t+1, t+1, false);	
		
		/*
		 * Convert to bin
		 * */			
		if(thresholds [t][1] == Double.POSITIVE_INFINITY){
			// New in V0.2.1: a time step without signal (see flatParts): nothing is segmented there
			selectedImp.changes = false;
			selectedImp.close();
			clearChannel(writeImp, channelWriteImp, t+1);
			progress.addToBar(0.8/(double)(channelImp.getNFrames()));
			continue;
		}
		selectedImp = doHysteresisThreshold(selectedImp, progress, thresholds [t]);
		
		/*
		 * Write back to image
		 * */		
		for(int s = 0; s < selectedImp.getNSlices(); s++){
			if(keepAwake) {
				stayAwake();
			}
			indexSelected = selectedImp.getStackIndex(1, s+1, 1)-1;
			indexWriteImp = writeImp.getStackIndex(channelWriteImp, s+1, t+1)-1;
			indexChannelImp = channelImp.getStackIndex(1, s+1, t+1)-1;
			for(int x = 0; x < selectedImp.getWidth(); x++){
				for(int y = 0; y < selectedImp.getHeight(); y++){
					if(selectedImp.getStack().getVoxel(x, y, indexSelected) == 0.0
							|| staysBackground(channelImp, x, y, indexChannelImp)){
						writeImp.getStack().setVoxel(x, y, indexWriteImp, 0.0);
					}else{
						/*	New V0.2.1: counted here so that the zero-intensity loss warning
						 *	fires for HYSTERESIS. */

						countSegmentedVoxel(writeImp, x, y, indexWriteImp, channelImp.getStack().getVoxel(x, y, indexChannelImp));
						if(!keepIntensities){
							writeImp.getStack().setVoxel(x, y, indexWriteImp, maxValue);
						}
					}
				}
			}
		}
		
		selectedImp.changes = false;
		selectedImp.close();
		System.gc();
		progress.addToBar(0.8/(double)(channelImp.getNFrames()));
	}
}

/**
 * Perform a hysteresis threshold on a single image.
 * From V0.2.0: runs the 3D-Suite command in batch mode so no window is displayed.
 * */
private ImagePlus doHysteresisThreshold(ImagePlus imp, ProgressReporter pD, double thresholds []) {
	pD.updateBarText("Hysteresis threshold - segmentation running");

	boolean previousBatch = ij.macro.Interpreter.isBatchMode();
	ij.macro.Interpreter.batchMode = true;
	ImagePlus bin = null;
	try{
		imp.show();
		IJ.run(imp, "3D Hysteresis Thresholding", "high=" + thresholds [1] + " low=" + thresholds [0]);
		bin = ij.macro.Interpreter.getLastBatchModeImage();
		if(bin == null || bin == imp){
			throw new RuntimeException("3D Hysteresis Thresholding returned no image"
					+ " - is the 3D ImageJ Suite installed?");
		}
		imp.hide();
		ij.macro.Interpreter.removeBatchModeImage(bin);
		return bin;
	}catch(Throwable e){
		// New in V0.2.1: Throwable, not only RuntimeException, so an Error cleans up too; rethrown unchanged
		imp.hide();	// New in V0.2.1: imp.show() registered it as a batch-mode image
		if(bin != null && bin != imp){
			bin.changes = false;
			bin.close();
		}
		throw e;
	}finally{
		ij.macro.Interpreter.batchMode = previousBatch;
	}
}

/*
 * 
 * */
private double [][] getHysteresisThresholds (ImagePlus imp, int settingsID, boolean seperateTimeSteps, ProgressReporter progress){
	int startGroup = 1, endGroup = imp.getNFrames();
	ImagePlus selectedImp;
//	double thresholds [][] = new double [1][2]; // first dim: image, 2nd dim: 0 = low, 1 = high
//	Arrays.fill(thresholds[0],Double.NaN);
	
//	if(seperateTimeSteps){
//		thresholds = new double [endGroup-startGroup+1][2];
//	}
	double thresholds [][] = new double [endGroup-startGroup+1][2];
	
	String chosenAlg = "";
	for(int i = 0; i < 2; i++) {
		if(i == 0) {
			chosenAlg = chosenLowAlg[settingsID];
			if(chosenAlg.equals(hystAlgorithms[0])) { // CUSTOM THR
				for(int t = startGroup-1; t < endGroup; t++){
					thresholds [t-(startGroup-1)][i] = customLowThr [settingsID];
				}
				continue;
			}
		}else if(i == 1) {
			chosenAlg = chosenHighAlg[settingsID];
			if(chosenAlg.equals(hystAlgorithms[0])) { // CUSTOM THR
				for(int t = startGroup-1; t < endGroup; t++){
					thresholds [t-(startGroup-1)][i] = customHighThr [settingsID];
				}
				continue;
			}
		}
		
		if(seperateTimeSteps){			
			for(int t = startGroup-1; t < endGroup; t++){
				selectedImp = getSelectedTimepoints(imp, t+1, t+1, false);
				if(stackMethodForStackWideMethod(chosenStackMethods[settingsID]).equals(STACK_POOLED)){
					thresholds [t-(startGroup-1)][i] = getHistogramThreshold(selectedImp, chosenAlg);
				}else if(chosenStackMethods[settingsID].equals(STACK_MIP)){
					selectedImp = maximumProjection(selectedImp, 1, selectedImp.getStackSize());
					thresholds [t-(startGroup-1)][i] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);					
				}else{
					thresholds [t-(startGroup-1)][i] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);		
				}				
				selectedImp.changes = false;
				selectedImp.close();
				System.gc();
				progress.addToBar(0.8/(endGroup-startGroup+1));
			}
		}else{
			selectedImp = getSelectedTimepoints(imp, startGroup, endGroup, false);
			if(stackMethodForStackWideMethod(chosenStackMethods[settingsID]).equals(STACK_POOLED)){
				thresholds [0][i] = getHistogramThreshold(selectedImp, chosenAlg);
			}else if(chosenStackMethods[settingsID].equals(STACK_MIP)){
				selectedImp = maximumProjection(selectedImp, 1, selectedImp.getStackSize());
				thresholds [0][i] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);	
			}else{
				thresholds [0][i] = getSingleSliceImageThreshold(selectedImp, 1, chosenAlg);	
			}
			for(int t = 0; t < thresholds.length; t++){
				thresholds [t][i] = thresholds [0][i];				
			}
			
			progress.addToBar(0.8);
			selectedImp.changes = false;
			selectedImp.close();			
			System.gc();
		}
	}
	return thresholds;
}

/**
 * Hysteresis thresholding needs the low threshold below the high one. Whether the two chosen
 * METHODS differ is checked once in validateSettings, but the resulting VALUES are only known
 * here, per image: an auto-threshold algorithm that returns 0 - which happens on sparse images,
 * where most voxels are exact zeros - inverts the pair. Hysteresis then cannot grow anything and
 * silently degenerates into a plain threshold at the low value, which looks like a successful
 * segmentation in the output image. So report it while the numbers are known.
 * */
private void warnOnHysteresisThresholdOrder(double thresholds [][], int channel, int task){
	String offending = "";
	int affected = 0;
	for(int t = 0; t < thresholds.length; t++){
		if(thresholds [t][1] == Double.POSITIVE_INFINITY) {
			continue;	// a time step without signal (flatParts): not segmented
		}
		if(!(thresholds [t][0] < thresholds [t][1])){	// also catches NaN and low == high
			affected++;
			if(affected <= 3){
				offending += (offending.isEmpty() ? "" : ", ")
					+ "time step " + (t+1) + ": low " + df3.format(thresholds [t][0])
					+ " >= high " + df3.format(thresholds [t][1]);
			}
		}
	}
	if(affected == 0)	return;

	progress.notifyMessage("Task " + (task+1) + "/" + tasks + ", channel " + channel
		+ ": the hysteresis low threshold is not below the high threshold"
		+ "\n(" + offending
		+ (affected > 3 ? ", and " + (affected - 3) + " more time step(s)" : "") + ")."
		+ "\nHysteresis keeps the regions above the low threshold that contain a voxel above the"
		+ "\nhigh threshold. With the pair inverted there is nothing left to grow, so the result"
		+ "\nis simply everything above the low threshold - and if that threshold is also near"
		+ "\nzero, the whole image. If the threshold is near zero or zero, the output will look"
		+ "\nsegmented but is not. Choose a more inclusive method for the low threshold and a stricter"
		+ "\none for the high threshold.",
		ProgressReporter.NOTIFICATION);
}

/**
 * Projects a range of planes of an image onto one plane, keeping for each pixel the brightest value along z (maximum
 * intensity projection). This way, cilia that lie in different z-planes all appear in a single 2D image and the 
 * image histrogram has a larger fraction of "cilia" voxels compared to a whole-stack histrogram, which can help
 * some intenstiy threshold algorithm to better distinguish cilia and background.
 *	- {@code startSlice} and {@code endSlice} are 1-based stack positions, and both are included. Values outside the
 *	  stack are moved to its first and last plane.
 *	- the output has the bit depth and calibration of {@code imp}, and the values are kept exactly, since a float holds
 *	  every 8-, 16- and 32-bit value
 *	- negative 32-bit values are kept, e.g. after a background subtraction that leaves values below 0
 *	- NaN voxels of a 32-bit image are skipped, so a pixel is NaN only if its whole column is NaN, e.g. in the black
 *	  squares of a stitched image stored as NaN. For 8- and 16-bit images, such a pixel would be 0.
 *
 * v0.2.1: performance optimization. The maximum of each pixel is now collected plane by plane from whole pixel arrays,
 * instead of a getVoxel call for every voxel. The values are unchanged, since 8-, 16- and 32-bit values fit exactly
 * into the float array. About 4 × faster (in a measurement by developer on private test images).
 * 
 * Also new in v0.2.1: the maximum starts at -Infinity instead of 0; before, negative 32-bit values were set to 0.
 *
 * @param imp the image to project; it is not changed
 * @param startSlice the first plane in the projection, 1-based stack position
 * @param endSlice the last plane in the projection, 1-based stack position
 * @return a new single-plane image with the maximum of each pixel over the planes startSlice to endSlice
 */
private ImagePlus maximumProjection(ImagePlus imp, int startSlice, int endSlice){
	//reset borders, if indicated start / end does not fit stack size
	if(startSlice < 1) {
		startSlice=1;
	}
	if(endSlice > imp.getStackSize()) {
		endSlice = imp.getStackSize();
	}
	
	//generate maximum intensity projection
	ImagePlus outImp = IJ.createImage("MIP", imp.getWidth(), imp.getHeight(), 1, imp.getBitDepth());
	
	// the maximum of every pixel, plane by plane (float holds every 8-, 16- and 32-bit value exactly)
	final int n = imp.getWidth() * imp.getHeight();
	float [] maximumAtPos = new float [n];
	Arrays.fill(maximumAtPos, Float.NEGATIVE_INFINITY);	// New in V0.2.1: not 0, which clipped negative 32-bit values
	for(int z = startSlice-1; z < endSlice; z++){
		ij.process.ImageProcessor plane = imp.getStack().getProcessor(z+1);
		for(int i = 0; i < n; i++){
			if(plane.getf(i) > maximumAtPos [i]){
				maximumAtPos [i] = plane.getf(i);
			}
		}
	}
	for(int y = 0; y < imp.getHeight(); y++){
		for(int x = 0; x < imp.getWidth(); x++){
			double maximum = maximumAtPos [y * imp.getWidth() + x];
			if(maximum == Double.NEGATIVE_INFINITY) {
				// no number in this column
				maximum = imp.getBitDepth() == 32 ? Double.NaN : 0.0;
			}
			outImp.getStack().setVoxel(x,y,0,maximum);
		}
	}
	outImp.setCalibration(imp.getCalibration());
	return outImp;
}

/**
 * The auto-threshold (its lower bound) of slice s of imp by the method chosenAlg,
 * for bright objects on a dark background.
 * 
 * New in V0.2.1:
 * Normally ImageJ sorts a 16-bit slice into 256 bins between its minimum and maximum. With the 16-bit histogram option
 * on, a 16-bit slice uses all 65536 bins instead, one per intensity. Since a single bright pixel stretches the 256 bins,
 * e.g. a saturated pixel at 65535 on a channel mostly below 2000, each bin then spans about 256 intensities, and the
 * threshold can only move in steps of 256. The full histogram places it at any intensity, so faint objects are not
 * lost to a coarse step.
 * 
 * If the method fails on the full histogram, the usual 256 bins are used and the user is notified.
 *
 * Additionally, new in V0.2.1: a 32-bit slice with any voxel that is not a number (NaN) or infinite gets the call of
 * ImageJ's Threshold dialog on its non-NaN and non-infinite voxels only, and +Infinity if it has no voxel with a
 * value. Every other slice gets that call as it is.
 *
 * @param imp		the channel
 * @param s			the slice, 1 <= s <= stack size
 * @param chosenAlg	an ImageJ auto-threshold method, e.g. "Otsu"
 * @return the lower threshold, in the slice's pixel intensities
 */
private double getSingleSliceImageThreshold (ImagePlus imp, int s, String chosenAlg){
	//calculate thresholds	
	imp.setSlice(s);
	imp.getProcessor().setSliceNumber(s);
	
	if(imp.getBitDepth() == 32){
		/*	New in V0.2.1: voxels that are not a number (NaN) or infinite are left out of the threshold. 
		 *	Such values typically come from pre-processing with the 'Divide by Background' function, in which a
		 *	division by zero creates them (0 / 0 -> NaN, x / 0 -> infinity) in background regions.
		 *	
		 *	Why this was introduced:
		 *	To find a threshold, ImageJ sorts the intensities of the slice into 256 bins. A NaN voxel lands in the lowest
		 *	bin, as if it were dark background. An infinite voxel makes the range endless. Either way the threshold comes
		 *	out wrong, or not as a number at all.
		 *	
		 *	How NaN and infinite voxels are excluded:
		 *	The same ImageJ call runs on a copy where only the voxels with a value count (a mask), with the bins
		 *	spread from their lowest to their highest value ("no-reset" keeps that range). The threshold is then the one
		 *	of the slice without these voxels. A slice without such voxels skips this and gets the call below.
		 *	
		 *	Tested (ImageJ 1.54p, 17 methods, 30 slices): slices without NaN and infinite voxels give the same threshold
		 *	as before; with 5 such voxels per slice, 493 of 510 thresholds equal those of the slice without them, the others
		 *	differ by one bin. 
		 */
		float [] pixels = (float []) imp.getProcessor().getPixels();
		int withValue = 0;
		for(int i = 0; i < pixels.length; i++) {
			if(Float.isFinite(pixels [i])) {
				withValue++;
			}
		}
		if(withValue < pixels.length){
			if(withValue == 0) {
				// no voxel with a value: nothing passes, as in a slice without signal
				return Double.POSITIVE_INFINITY;
			}
			ij.process.ImageProcessor ip = imp.getProcessor().duplicate();
			ij.process.ByteProcessor mask = new ij.process.ByteProcessor(ip.getWidth(), ip.getHeight());
			double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
			for(int i = 0; i < pixels.length; i++) {
				if(Float.isFinite(pixels [i])) {
					mask.set(i, 255);
					min = Math.min(min, pixels [i]);
					max = Math.max(max, pixels [i]);
				}
			}
			if(min == max) {
				/*
				 * All voxels with a value have the same value (e.g. 0): no signal, so nothing passes, as in a slice without
				 * signal (flatParts). A finite threshold would let the infinite voxels pass. setMinAndMax(0, 0) would
				 * also reset the range to all voxels, the infinite ones included (threshold infinite or not a number).
				 */
				return Double.POSITIVE_INFINITY;
			}
			ip.setRoi(new java.awt.Rectangle(0, 0, ip.getWidth(), ip.getHeight()));
			ip.setMask(mask);
			ip.setMinAndMax(min, max);
			ip.setAutoThreshold(chosenAlg + " dark no-reset");
			return ip.getMinThreshold();
		}
	}
	
	if(useFull16BitHistogram(imp) && full16BitWorks(imp, chosenAlg, s, false)){
		/*	New in V0.2.1: with the 16-bit histogram option, a 16-bit slice is thresholded on all 65536 bins. Intermodes and
		 *	Minimum smooth the histogram until it has two maxima and give up after 10000 passes, which a sparse 65536-bin
		 *	histogram often needs (tested: threshold 0, the whole channel foreground). full16BitWorks detects that, and the
		 *	usual histogram is used instead. */
		imp.getProcessor().setAutoThreshold(chosenAlg + " dark 16-bit");
	}else{
		/*	New in V0.2.1: the string call, as ImageJ's Threshold dialog (Image > Adjust > Threshold) makes it, so a slice,
		 *	a projection and a 2D image get the threshold the dialog shows, as the stack histogram already did. V0.0.2 to
		 *	V0.2.0 used setAutoThreshold(Method, true): up to ImageJ 1.54f it gave the same threshold as the string call;
		 *	from 1.54g on its range starts one histogram bin lower than the dialog's (8 bit: one grey level; 16 and 32 bit:
		 *	one of 256 bins), because ImageJ 1.54g made that bin depend on a flag that only a string call sets (ImageJ
		 *	source checked at tags 1.52a to 1.54p). The string call also resets ImageJ's flag for the 16-bit histogram,
		 *	which the processor of a stack keeps from slice to slice, so a slice after one thresholded on the full 16-bit
		 *	histogram (above) gets the usual histogram here. */
		imp.getProcessor().setAutoThreshold(chosenAlg + " dark");
	}
	//Before V0.0.2: IJ.setAutoThreshold(imp, (chosenAlg + " dark"));
	//V0.0.2 to V0.2.0: imp.getProcessor().setAutoThreshold(Method.valueOf(Method.class, chosenAlg), true);
	imp.getProcessor().setSliceNumber(s);	
	return imp.getProcessor().getMinThreshold();
}


/**
 * A copy of a range of time points of an image, with all their z-planes.
 *	- {@code firstTimepoint} and {@code lastTimepoint} are 1-based, and both are included
 *	  (1 <= firstTimepoint <= lastTimepoint <= imp.getNFrames()); this is not checked
 *	- only channel 1 is copied, since every caller passes a single-channel image. With several channels, the other
 *	  channels of the output would stay 0.
 *	- the output keeps the bit depth and calibration of {@code imp}, and gets a duplicate of its overlay if
 *	  {@code copyOverlay} is set
 *
 * v0.2.1: performance optimization. Each plane is now copied as a whole pixel array (see copyPlane), instead of a
 * getVoxel/setVoxel call for every voxel. Since the output always has the bit depth of imp, the arrays are copied as
 * they are, and the old voxel-wise copy did not change any value either, so the copy is identical. About 75 × faster
 * (in the developer's measurement of private test data).
 *
 * @param imp the image to copy from, with one channel; it is not changed
 * @param firstTimepoint the first time point to copy, 1-based
 * @param lastTimepoint the last time point to copy, 1-based
 * @param copyOverlay if true, the copy gets a duplicate of the overlay of imp
 * @return a new image with the time points firstTimepoint to lastTimepoint of imp, numbered from 1
 */
private ImagePlus getSelectedTimepoints (ImagePlus imp, int firstTimepoint, int lastTimepoint, boolean copyOverlay){
	ImagePlus outImp = IJ.createHyperStack("Selected Timepoints", imp.getWidth(), imp.getHeight(),
			imp.getNChannels(), imp.getNSlices(), lastTimepoint-firstTimepoint+1, imp.getBitDepth());
	for(int t = firstTimepoint; t <= lastTimepoint; t++){
		if(keepAwake) {
			stayAwake();
		}
		for(int s = 0; s < imp.getNSlices(); s++){
			copyPlane(imp.getStack(), imp.getStackIndex(1, s+1, t)-1, outImp.getStack(), outImp.getStackIndex(1, s+1, t - firstTimepoint + 1)-1);
		}
	}
	outImp.setOpenAsHyperStack(true);
	outImp.setCalibration(imp.getCalibration());
	if(copyOverlay && imp.getOverlay() != null) {
		outImp.setOverlay(imp.getOverlay().duplicate());
	}
	return outImp;
}

/**
 * The auto-threshold (its lower bound) of all slices of imp together ("stack" histogram) by the method algorithm, for
 * bright objects on a dark background.
 *
 * @param imp		the channel
 * @param algorithm	an ImageJ auto-threshold method, e.g. "Otsu"
 * @return the lower threshold, in the channel's pixel intensities
 */
private double getHistogramThreshold (ImagePlus imp, String algorithm){
	/*	New in V0.2.1: " 16-bit" with the 16-bit histogram option, unless the method fails on it (see full16BitWorks). */
	boolean full16 = useFull16BitHistogram(imp) && full16BitWorks(imp, algorithm, 1, true);
	
	/*
	 * Calculate thresholds (New in V0.2.1: " 16-bit" when chosen)
	 * The stack call, not ip.setAutoThreshold(Method, true): only it uses the histogram of all slices and offers " 16-bit"
	 */
	IJ.setAutoThreshold(imp, (algorithm +" dark stack" + (full16 ? " 16-bit" : "")));
		
	return imp.getProcessor().getMinThreshold();
}

/**
 * New in V0.2.1: Checks whether the automatic threshold of the channel being segmented should use the full 16-bit histogram
 * (65536 bins, one per intensity) instead of ImageJ's usual 256 bins. True only if the option is on for this channel and the
 * image is 16-bit:
 * 	- an 8-bit image already has one bin per intensity, so the option would change nothing;
 * 	- a 32-bit image has no fixed set of intensities that could each get a bin.
 */
private boolean useFull16BitHistogram(ImagePlus imp){
	return imp.getBitDepth() == 16 && histogram16bit != null && currentChannelIndex >= 0
			&& currentChannelIndex < histogram16bit.length && histogram16bit [currentChannelIndex];
}

/**
 * New in V0.2.1: Checks whether the method finds a threshold on the full 16-bit histogram. Intermodes and Minimum smooth
 * the histogram until it has two maxima, and give up after 10000 passes. A sparse 65536-bin histogram, with many empty bins
 * between occupied intensities, often needs more passes, so these methods then fail (tested: threshold 0, so the whole
 * channel became foreground). The other methods compute their threshold without a pass limit, so they always find one.
 * On failure the usual 256-bin histogram is used, and the user is notified once per channel and method in each image.
 * So a sparse channel is still segmented, e.g. Intermodes falls back to the usual histogram instead of marking every
 * voxel as object.
 *
 * @param imp	the channel, 16-bit
 * @param alg	an ImageJ auto-threshold method
 * @param slice	the slice, 1 <= slice <= stack size; unused when stack is true
 * @param stack	true for the histogram of all slices together, as in getHistogramThreshold
 * @return true if the full histogram gives a threshold
 */
private boolean full16BitWorks(ImagePlus imp, String alg, int slice, boolean stack){
	if(!alg.equals("Intermodes") && !alg.equals("Minimum"))	return true;
	int [] h = new int [65536];
	for(int s = stack ? 1 : slice; s <= (stack ? imp.getStackSize() : slice); s++){
		int [] hs = imp.getStack().getProcessor(s).getHistogram();
		for(int b = 0; b < hs.length && b < h.length; b++)	h [b] += hs [b];
	}
	int lowest = 0;
	while(lowest < h.length - 1 && h [lowest] == 0)	lowest++;
	// AutoThresholder reports the failure as 0 (its -1 is mapped to 0): a level at or below the lowest occupied grey level
	// would make the whole channel foreground, which for these two methods means the search failed
	if(new ij.process.AutoThresholder().getThreshold(Method.valueOf(Method.class, alg), h) > lowest)	return true;
	String note = "Channel " + channelIDs [currentChannelIndex] + ": " + alg + " found no threshold on the full 16-bit histogram"
			+ " (it stops after 10000 smoothing passes), so the usual histogram is used";
	if(!note.equals(lastFallbackNote)){
		progress.notifyMessage(note, ProgressReporter.NOTIFICATION);
		lastFallbackNote = note;
	}
	return false;
}

/**
 * New in V0.2.1: checks whether the segmentation method computes automatic thresholds from a histogram, so the 16-bit
 * histogram option can act on it. The settings file writes the option's line only for these methods.
 * 	- yes: the plain thresholds (e.g. Otsu), HYSTERESIS and EXPANSION;
 * 	- no: CUSTOM threshold (a fixed value), CANNY 3D (its own edge thresholds), RIDGE DETECTION and SPOT DETECTION
 * 	  (no histogram threshold), PHANSALKAR (a local threshold from mean and deviation) and the FRACTION methods (a
 * 	  fraction of the way from background to signal level).
 * The check is per method, not per setting. HYSTERESIS with both thresholds custom, or EXPANSION with a custom extent and
 * ridge or spot seeds, counts as yes although no automatic threshold is computed. The option then has no effect, and the
 * settings file carries a line that changes nothing when read back.
 */
static boolean usesAutoThresholds(String alg){
	return !("CUSTOM threshold".equals(alg) || "CANNY 3D".equals(alg) || RIDGE_DETECTION.equals(alg)
			|| SPOT_DETECTION.equals(alg) || ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(alg)
			|| ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(alg));
}

/**
 * As usesAutoThresholds, with the settings of channel c: false also for HYSTERESIS with both thresholds custom and for
 * EXPANSION with a custom extent and no automatic seed threshold (spot or ridge seeds, or a custom seed threshold).
 * The stack handling then changes nothing, so the notes on it say so or stay away.
 * @param c	the channel index (0-based, as chosenAlgorithms)
 */
private boolean hasAutoThreshold(int c){
	if(chosenAlgorithms [c].equals("HYSTERESIS threshold")){
		return !(chosenLowAlg [c].equals(hystAlgorithms [0]) && chosenHighAlg [c].equals(hystAlgorithms [0]));
	}
	if(chosenAlgorithms [c].equals(EXPANSION_SEEDS) && expansionSettings [c] != null){
		ciliaQ_Prep_jnh.expansion.ExpansionSettings es = expansionSettings [c];
		return !es.customValueForLowThreshold()
				|| (ciliaQ_Prep_jnh.expansion.ExpansionSettings.SEED_HIGH.equals(es.seedSource) && !es.customValueForSeedThreshold());
	}
	return usesAutoThresholds(chosenAlgorithms [c]);
}

private void segmentImage(ImagePlus imp, double threshold, int z, ImagePlus impTemp, int zTemp){
	double maxValue = Math.pow(2.0, imp.getBitDepth()) - 1;		
	for(int x = 0; x < imp.getWidth(); x++){
		for(int y = 0; y < imp.getHeight(); y++){
			double pxintensity = impTemp.getStack().getVoxel(x,y,zTemp);
			/*	Changed V0.2.1: a voxel is kept only if it is at or above the threshold, so a voxel that is not a number (NaN)
			 *	stays background in every style. Before, a voxel was removed only if below the threshold, which NaN never
			 *	is, so NaN passed every threshold, and a binary output set it to the maximum. +Infinity (a part without
			 *	signal, flatParts) removes every voxel, an infinite one too. */
			if(!(pxintensity >= threshold) || threshold == Double.POSITIVE_INFINITY || staysBackground(pxintensity)){
				imp.getStack().setVoxel( x, y, z, 0.0);
			}else{
				countSegmentedVoxel(imp, x, y, z, pxintensity);		// zero-intensity loss warning, infinite voxels
				if(keepIntensities == false){
					imp.getStack().setVoxel( x, y, z, maxValue);
				}
			}
		}
	}
}

/**
 *	New in V0.2.1: the third segmentation style ("... unless 0 after preprocessing"). A voxel that is 0 or undefined
 *	(NaN) after preprocessing stays background whatever the threshold: e.g. the zero background of a cropped or masked
 *	image, which a threshold at or below 0 would make foreground, or 0/0 after Divide by Background.
 *	@param preprocessed	the voxel's value after preprocessing
 */
private boolean staysBackground(double preprocessed){
	return zeroStaysBackground && (preprocessed == 0.0 || preprocessed != preprocessed);
}

/**	New in V0.2.1: as staysBackground(double), for a voxel of the preprocessed channel (index: 0-based stack index);
 *	reads the voxel only with the third output image style. */
private boolean staysBackground(ImagePlus preprocessed, int x, int y, int index){
	return zeroStaysBackground && staysBackground(preprocessed.getStack().getVoxel(x, y, index));
}

/**
 *	Count one voxel that passed the threshold, and whether it will be written as 0 anyway.
 *
 *	Only meaningful with "keep intensities": the binary styles write the channel maximum, so no mask
 *	voxel is lost and the count would always be 0. Reported by reportMaskMetrics.
 *
 *	Also counts whether the voxel was +Infinity after preprocessing, for the note on infinite voxels in
 *	reportMaskMetrics.
 *
 *	@param preprocessed	the voxel's value after preprocessing
 */
private void countSegmentedVoxel(ImagePlus imp, int x, int y, int z, double preprocessed){
	if(currentChannelIndex < 0 || maskVoxelCount == null
			|| currentChannelIndex >= maskVoxelCount.length)	return;
	maskVoxelCount [currentChannelIndex] ++;
	if(preprocessed == Double.POSITIVE_INFINITY) {
		infiniteVoxelCount [currentChannelIndex] ++;
	}
	if(keepIntensities && imp.getStack().getVoxel(x, y, z) == 0.0){
		zeroIntensityVoxelCount [currentChannelIndex] ++;
	}
}

private boolean requestHysteresisPrefs(String task, int c) {
	GenericDialog gd = new GenericDialog(PLUGIN_NAME + " - Hysteresis thresholding");
	gd.setInsets(0,0,0);
	gd.addMessage(PLUGIN_NAME + " - Version " + PLUGIN_VERSION + " - Hysteresis thresholding", SUPER_HEADING_FONT);
	gd.setInsets(5,0,0);
	gd.addMessage("Insert processing settings for " + task, HEADING_FONT);
	gd.setInsets(5,0,0);
	gd.addMessage("Click the help button for more guidance on how to use hysteresis thresholding.", INSTRUCTIONS_FONT);
	
	gd.setInsets(10,0,0);
	gd.addChoice("Select method for low threshold", hystAlgorithms, chosenLowAlg [c]);
	gd.setInsets(0,0,0);
	gd.addNumericField("Low threshold (if 'CUSTOM threshold' is chosen)", customLowThr [c], 5);
	gd.setInsets(0,0,0);
	gd.addChoice("Select method for high threshold", hystAlgorithms, chosenHighAlg [c]);
	gd.setInsets(0,0,0);
	gd.addNumericField("High threshold (if 'CUSTOM threshold' is chosen)", customHighThr [c], 5);

	gd.addHelp("https://github.com/hansenjn/CiliaQ/wiki/Hysteresis-threshold-in-CiliaQ-Preparator");
	gd.showDialog();

	// read and process variables--------------------------------------------------
	chosenLowAlg [c] = gd.getNextChoice();
	customLowThr [c] = gd.getNextNumber();
	chosenHighAlg [c] = gd.getNextChoice();
	customHighThr [c] = gd.getNextNumber();
	if (gd.wasCanceled()) {
		return false;
	}
	if (gd.invalidNumber()) {
		// New in V0.2.1, see invalidNumberMessage
		IJ.error(PLUGIN_NAME, invalidNumberMessage(gd));
		return false;
	}
	return true;
}

private void addSettingsBlockToPanel(TextCollector tp, Date startDate, String name, boolean multiSeries, int series){
	tp.append("Starting date:	" + FullDateFormatter.format(startDate));
	if(multiSeries) {
		tp.append("Image name:	" + name + "	series:	" + (series+1));
	}else{
		tp.append("Image name:	" + name);		
	}
	tp.append("Preparation settings:	");
	tp.append("	Segmentation style:	" + chosenImageStyle);
	tp.append("	Number format:	" + ChosenNumberFormat);	// New in V0.2.1: read back by importSettings, so a settings file reproduces it
	
	for(int i = 0; i < channelIDs.length; i++){
		tp.append("	Segmented channel " + (i+1));
		tp.append("		Channel Nr:	" + df0.format(channelIDs [i]));
		if(includeDuplicateChannel [i]){
			tp.append("		Channel duplicated to include a copy of the channel that is not segmented.");
		}else{tp.append("");}
		if(medianFilter [i]){
			tp.append("		Median filter before blurring:	" + Numbers.exact(medianRadius[i], 3));
		}else{tp.append("");}
		if(preBlur [i]){
			tp.append("		Gaussian blur before background removal:	" + Numbers.exact(preBlurRadius[i], 3));
		}else{tp.append("");}
		if(subtractBackground [i]){
			tp.append("		Subtract Background:	" + Numbers.exact(subtractBGRadius[i], 3));
		}else{tp.append("");}
		if(divideBackground [i]){
			tp.append("		Divide By Background:	" + Numbers.exact(divideBGRadius[i], 3));
		}else{tp.append("");}
		if(additionalBlur [i]){
			tp.append("		Additional blur with Gaussian:	" + Numbers.exact(additionalBlurRadius[i], 3));
		}else{tp.append("");}
		if("CANNY 3D".equals(chosenAlgorithms [i])){
			tp.append("		Segmentation method:	" + "Canny 3D Thresholder, a plugin by Sebastian Rassmann,"
					+ " see https://github.com/sRassmann/canny3d-thresholder for a description.");
			tp.append("			Gauss sigma:	" + cannySettings[i].getGaussSigma());
			tp.append("			Canny alpha:	" + cannySettings[i].getCannyAlpha());
			tp.append("			Low threshold method (hysteresis thresholding):	" + cannySettings[i].getLowThresholdAlgorithm());
			if(cannySettings[i].customValueForLowThreshold()) {
				tp.append("			Manually selected low threshold:	" + cannySettings[i].getLowThreshold());
			}
			tp.append("			High threshold method (hysteresis thresholding):	" + cannySettings[i].getHighThresholdAlgorithm());
			if(cannySettings[i].customValueForHighThreshold()) {
				tp.append("			Manually selected high threshold:	" + cannySettings[i].getHighThreshold());
			}
			if(separateTimesteps[i]) {
				// New in V0.2.1: CANNY 3D pools its thresholds over the time steps without it
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");
			}
		}else if ("HYSTERESIS threshold".equals(chosenAlgorithms [i])){
			tp.append("		Segmentation method:	" + "HYSTERESIS threshold");
			tp.append("			Low threshold method (hysteresis thresholding):	" + chosenLowAlg [i]);
			if(chosenLowAlg [i].equals(hystAlgorithms [0])) {
				tp.append("			Manually selected low threshold:	" + customLowThr [i]);
			}
			tp.append("			High threshold method (hysteresis thresholding):	" + chosenHighAlg [i]);
			if(chosenHighAlg [i].equals(hystAlgorithms [0])) {
				tp.append("			Manually selected high threshold:	" + customHighThr [i]);
			}
			if(chosenHighAlg [i].equals(hystAlgorithms[0]) && chosenLowAlg [i].equals(hystAlgorithms[0])){
			}else {
				tp.append("		Stack processing:	" + chosenStackMethods [i]);
			}
			if(separateTimesteps[i]) {
				// Added in V0.2.1 for clarity when loading
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");
			}
		}else if ("CUSTOM threshold".equals(chosenAlgorithms[i])){
			tp.append("		Segmentation method:	" + "CUSTOM threshold");
			tp.append("			Custom threshold value:	" + Numbers.exact(customThr [i], 6));
		}else if (RIDGE_DETECTION.equals(chosenAlgorithms[i])){
			tp.append("		Segmentation method:	" + "RIDGE DETECTION (filaments), Steger line detector"
					+ " - CiliaQ's modified, deterministic copy of the Ridge Detection plugin by Thorsten"
					+ " Wagner and Mark Hiner (upstream commit ad4f34d; changes listed on"
					+ " github.com/hansenjn/CiliaQ_Preparator),"
					+ " see https://imagej.net/plugins/ridge-detection for a description.");
			tp.append(indentReport(ridgeSettings [i].report()));
			if(separateTimesteps[i]) {
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");
			}
		}else if (ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME.equals(chosenAlgorithms[i])){
			tp.append("		Segmentation method:	" + ciliaQ_Prep_jnh.local_threshold.PhansalkarSettings.NAME
					+ " - a local threshold that copes with objects differing in brightness across the"
					+ " image. Computed in-house on the original bit depth.");
			if(phansalkarSettings [i] != null)	tp.append(indentReport(phansalkarSettings [i].report()));
			/*	No Stack processing line: a local threshold surface is 2D by nature, so it is always
			 *	per slice and the stack-processing choice does not apply. Printing one would imply a
			 *	setting had an effect that it does not. */
			tp.append("		Stack processing:	not applicable (a local threshold is computed per slice)");
			if(separateTimesteps[i]) {
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");
			}
		}else if (ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.isFractionMethod(
				chosenAlgorithms[i])){
			boolean loc = ciliaQ_Prep_jnh.fraction_threshold.FractionSettings.LOCAL.equals(
					chosenAlgorithms[i]);
			tp.append("		Segmentation method:	" + chosenAlgorithms [i] + " - the threshold sits at a"
					+ " fraction of the way from the background level up to the signal level"
					+ (loc ? ", computed per tile and floored at the global value." : "."));
			if(fractionSettings [i] != null)	tp.append(indentReport(fractionSettings [i].report(loc)));
			tp.append("		Stack processing:	" + chosenStackMethods [i]);
			if(separateTimesteps[i]) {
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");
			}
		}else if (EXPANSION_SEEDS.equals(chosenAlgorithms[i])){
			tp.append("		Segmentation method:	" + "EXPANSION from seeds - competitive growth from"
					+ " seeds into the thresholded object extent, producing a label image."
					+ " Separates touching objects; crossing objects are left whole on purpose.");
			tp.append(indentReport(expansionSettings [i].report()));
			tp.append("		Stack processing:	" + chosenStackMethods [i]);
			if(separateTimesteps[i]) {
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");
			}
		}else if (SPOT_DETECTION.equals(chosenAlgorithms[i])){
			tp.append("		Segmentation method:	" + "SPOT DETECTION (multi-scale Difference-of-Gaussians"
					+ " followed by maximum detection).");
			tp.append(indentReport(spotSettings [i].report()));
			if(separateTimesteps[i]) {
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");
			}
		}else{
			tp.append("		Segmentation method:	applying intensity threshold based on the " + chosenAlgorithms [i] + " threshold algorithm.");
			tp.append("		Stack processing:	" + chosenStackMethods [i]);
			if(separateTimesteps[i]) {
				tp.append("		Every time step separately segmented.");
			}else {
				tp.append("");				
			}
		}
		
		if(histogram16bit [i] && usesAutoThresholds(chosenAlgorithms [i])) {
			// New in V0.2.1, only where it acts
			tp.append("		Automatic thresholds from the full 16-bit histogram.");			
		}
	}
	tp.append("");
}

/**	The ridge settings of a settings-file block, shared by RIDGE DETECTION and the seed tool's ridge seeds
 * 	(whose block nests the same labels one level deeper; readIndentedBlock collects both levels).
 * 	@return null, or the setting whose choice this version does not know (the caller refuses the file) */
private String readRidgeBlock(java.util.HashMap<String, String> kv, ciliaQ_Prep_jnh.ridge_detection.RidgeSettings rs){
	rs.lineWidth = blockDouble(kv, "Expected filament width", rs.lineWidth);
	rs.sensitivity = blockDouble(kv, "Contrast sensitivity", rs.sensitivity);
	rs.minLength = blockDouble(kv, "Minimum filament length", rs.minLength);
	String maxL = blockValue(kv, "Maximum filament length");
	rs.maxLength = (maxL == null || maxL.contains("unlimited")) ? 0.0
			: parseNum(maxL, "Maximum filament length");
	rs.resolveCrossings = blockBoolean(kv, "Resolve crossings", rs.resolveCrossings);
	rs.darkLine = blockBoolean(kv, "Dark line", rs.darkLine);

	/*
	 * These three are Steger detector switches that the dialog exposes, each on a line of its own
	 * (see RidgeSettings.report()).
	 */
	rs.correctPosition = blockBoolean(kv, "Correct position", rs.correctPosition);
	rs.estimateWidth = blockBoolean(kv, "Estimate width", rs.estimateWidth);
	rs.extendLine = blockBoolean(kv, "Extend line", rs.extendLine);

	/*
	 * Z method and clean-up rules. Each label exactly as report() writes it (an
	 * exact label wins in blockValue); a choice not in the list is returned, and the file is refused.
	 */
	String zm = blockValue(kv, "Z method");
	if (zm != null) {
		rs.zMethod = matchName(zm, ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.Z_METHODS);
		if (rs.zMethod == null)
			return "Z method: " + zm;
	}
	rs.copyRule = blockBoolean(kv, "Copy rule", rs.copyRule);
	rs.copyRatio = blockDouble(kv, "Copy brightness ratio", rs.copyRatio);
	rs.copyReach = blockDouble(kv, "Copy reach (line widths)", rs.copyReach);
	rs.kinkRule = blockBoolean(kv, "Kink rule", rs.kinkRule);
	rs.kinkAngle = blockDouble(kv, "Kink angle (degrees)", rs.kinkAngle);
	rs.branchRule = blockBoolean(kv, "Branch rule", rs.branchRule);
	String sp = blockValue(kv, "Short pieces");
	if (sp != null) {
		rs.shortPieces = matchName(sp, ciliaQ_Prep_jnh.ridge_detection.RidgeSettings.SHORT_CHOICES);
		if (rs.shortPieces == null)
			return "Short pieces: " + sp;
	}
	rs.trimForks = blockDouble(kv, "Trim forks at filament ends (line widths)", rs.trimForks);
	rs.crossingRule = blockBoolean(kv, "Crossing rule", rs.crossingRule);
	rs.parallelRule = blockBoolean(kv, "Parallel rule", rs.parallelRule);
	rs.turnRelease = blockBoolean(kv, "Turn release", rs.turnRelease);
	rs.zProfileSmoothing = blockDouble(kv, "Z-profile smoothing (px, 0 = automatic)",
			rs.zProfileSmoothing);
	rs.turnAngle = blockDouble(kv, "Turn release angle (degrees)", rs.turnAngle);
	rs.turnTangent = blockDouble(kv, "Turn release tangent (line widths)", rs.turnTangent);
	rs.turnContinuity = blockDouble(kv, "Turn release continuity", rs.turnContinuity);
	rs.advancedOverride = blockBoolean(kv, "Advanced values overridden by user", false);
	
	/*	The Steger values are only present when they were overridden or already
	 *	derived; when derived they were written for a PREVIOUS image, so they must
	 *	not be restored - deriveFromRange will recompute them for the new one. */
	if(rs.advancedOverride){
		rs.sigma = blockDouble(kv, "Sigma", rs.sigma);
		rs.upperThreshold = blockDouble(kv, "Upper threshold", rs.upperThreshold);
		rs.lowerThreshold = blockDouble(kv, "Lower threshold", rs.lowerThreshold);
	}
	return null;
}

/**	Read a settings sub-block as key/value pairs instead of a fixed line sequence.
*
*	In prior versions, reading Canny and Hysteresis settings consumed a fixed number of lines with br.readLine()
*	and abort with IJ.error if any is not the expected one. With new methods from V0.2.1 on, having blocks that
*	vary in length: RidgeSettings.report() emits either one "derived from the image" line or five lines with
*	the Steger values, depending on whether the values existed when it was written. A key/value read is
*	also insensitive to future reordering or added fields.
*
*	Uses mark/reset so the line that ends the block is put back for the outer loop to handle - without
*	that, the sub-parser would swallow the next channel's header.
*
*	@param br	positioned just after the "Segmentation method:" line
*	@return		text before the last tab (trimmed) -> text after it, for every indented line of the block
*/
private java.util.HashMap<String,String> readIndentedBlock(BufferedReader br) throws java.io.IOException {
	java.util.HashMap<String,String> kv = new java.util.HashMap<String,String>();
	while(true){
		br.mark(8192);
		String l = br.readLine();
		if(l == null)	break;
		if(l.trim().length() == 0)	continue;			// report() pads with blank lines
		/*
		 * Entries sit at three tabs. The block's own heading ("Ridge detection settings:") sits at two,
		 * so it has to be skipped explicitly: stopping at it would return an EMPTY map, which silently
		 * restores every default instead of the saved values.
		 * Only a two-tab line ending in "settings:" may be skipped: the other two-tab line the writer
		 * can emit here is "Every time step separately segmented.", and that one belongs to the outer
		 * loop. Swallowing it would silently drop separateTimesteps.
		 */
		if(l.startsWith("			")){
			// three tabs or deeper: an entry of this block
		}else if(l.startsWith("		") && l.trim().endsWith("settings:")){
			continue;									// the block heading
		}else{
			br.reset();									// not ours - give it back
			break;
		}
		int t = l.lastIndexOf("	");
		if(t < 0)	continue;
		kv.put(l.substring(0, t).trim(), l.substring(t + 1).trim());
	}
	return kv;
}

/**	New in V0.2.1: the entry of names that saved equals, ignoring case and surrounding spaces, or null. Exact, not
 *	contains: "IsoData" is part of "IJ_IsoData". */
private static String matchName(String saved, String [] names){
	saved = saved.trim();
	for(String n : names)	if(saved.equalsIgnoreCase(n))	return n;
	return null;
}

/**	@return the raw value whose key starts with keyPrefix, or null. Prefix matching keeps callers free of
*	the unit suffixes in the keys, e.g. "Expected filament width (px)". Use this rather than
*	HashMap.get: an exact get() silently misses every key that carries a unit.
*
*	New V0.2.1: an exact label wins; otherwise the SHORTEST label that starts with keyPrefix (ties broken
*	alphabetically, so the result never depends on HashMap order). "Tile size" still finds "Tile size (px)",
*	but "Signal percentile" can no longer pick up "Signal percentile (per tile)". */
private String blockValue(java.util.HashMap<String,String> kv, String keyPrefix){
	String exact = kv.get(keyPrefix);
	if(exact != null)	return exact;
	String best = null;
	for(String k : kv.keySet()){
		if(!k.startsWith(keyPrefix))	continue;
		if(best == null || k.length() < best.length() || (k.length() == best.length() && k.compareTo(best) < 0))	best = k;
	}
	return best == null ? null : kv.get(best);
}

private double blockDouble(java.util.HashMap<String,String> kv, String keyPrefix, double fallback){
	String v = blockValue(kv, keyPrefix);
	return v == null ? fallback : parseNum(v, keyPrefix);
}

/**	A missing line keeps the default. A value other than true or false refuses the file (importSettings), as a number
 * 	that cannot be read does (parseNum). */
private boolean blockBoolean(java.util.HashMap<String,String> kv, String keyPrefix, boolean fallback){
	String v = blockValue(kv, keyPrefix);
	if(v == null)	return fallback;
	if(v.trim().equalsIgnoreCase("true"))	return true;
	if(v.trim().equalsIgnoreCase("false"))	return false;
	throw new IllegalArgumentException("\"" + keyPrefix + "\" is " + v.trim() + ", not true or false");
}

/**	Decimal-comma tolerant parse, matching what the rest of the reader does by hand at every
 * 	call site. A value that is no number refuses the file (importSettings), as in the lines of the other methods.
 * 	@param setting	the setting, named in the refusal */
private double parseNum(String s, String setting){
	s = s.trim();
	if(s.contains(",") && !s.contains("."))	s = s.replace(",", ".");
	try{
		return Double.parseDouble(s);
	}catch(NumberFormatException e){
		throw new IllegalArgumentException("\"" + setting + "\" is " + s + ", not a number");
	}
}

/**	Fit a settings-object report() block into the settings section's indentation.
*	report() emits its heading at one tab and its entries at two; the settings section puts headings at
*	two tabs ("Segmentation method:") and entries at three, so one tab is added to every non-blank line.
*	Trailing blank lines are dropped, because each would be an empty line in the report. */
private String indentReport(String report){
	if(report == null)	return "";
	String [] lines = report.split("\n", -1);
	StringBuilder sb = new StringBuilder();
	int last = lines.length - 1;
	while(last >= 0 && lines [last].trim().length() == 0)	last--;
	for(int i = 0; i <= last; i++){
		if(i > 0)	sb.append("\n");
		if(lines [i].trim().length() > 0)	sb.append("	");
		sb.append(lines [i]);
	}
	return sb.toString();
}

/** Write text straight to disk, bypassing ImageJ I/O (and the macro recorder). 
 * Added in version V0.2.0. New in V0.2.1: returns whether the file was written, and always closes it. */
private boolean writeTextFile(String path, String text){
	try(java.io.BufferedWriter bw = new java.io.BufferedWriter(new java.io.FileWriter(path))){
		// Closed even if writing fails, so the file is not left locked
		if(text != null) bw.write(text);
		return true;
	}catch(java.io.IOException e){
		progress.notifyMessage("Could not write metadata file '" + path + "': " + e.getMessage(),
			ProgressReporter.ERROR);
		return false;
	}
}

/**
 * New in V0.2.1: after an image's report could not be written. A file of that name that is still there is an earlier
 * run's report that could not be removed after the save either (read-only, or open in another program on Windows),
 * or a new one written only in part (e.g. a full disk). Either way it is not the complete report of the image just
 * saved - say so.
 */
private void warnIfOldReportStays(String path, int task){
	if(new java.io.File(path).exists()){
		progress.notifyMessage("Task " + (task+1) + "/" + tasks + ": " + path + " is not the complete report of the image just saved"
				+ " (it could not be replaced or completed - read-only, open in another program, or the disk full?).", ProgressReporter.ERROR);
	}
}

/**
 * Passes on what must end the whole run, not just one image or plane: a
 * cancelled macro (Esc, or ImageJ stopping a macro after one of its own errors,
 * RuntimeException "Macro canceled") and a stopped thread (ThreadDeath: Abort
 * Macro, the Script Editor's Kill). Called first in every catch that would
 * otherwise go on with the next image or plane. ThreadDeath is recognised by
 * its name: Java 8 throws it in a stopped thread, but from Java 20 on threads
 * can no longer be stopped and the class is marked for removal. Without a
 * reference to the class, this compiles without a warning and runs on every
 * Java version.
 * 
 * New in V0.2.1
 */
public static void rethrowIfRunEnds(Throwable e){
	if(e.getClass().getName().equals("java.lang.ThreadDeath")) {
		throw (Error) e;
	}
	if(e instanceof RuntimeException && ij.Macro.MACRO_CANCELED.equals(e.getMessage())) {
		throw (RuntimeException) e;
	}
}

/**
 * New in V0.2.1: the number of series in a file, as Bio-Formats reads it (the metadata only); 1 if it cannot be read.
 */
private static int countSeries(String path){
	loci.formats.ImageReader reader = new loci.formats.ImageReader();
	try{
		reader.setId(path);
		return Math.max(1, reader.getSeriesCount());
	}catch(Throwable e){
		rethrowIfRunEnds(e);
		return 1;
	}finally{
		try{
			reader.close();
		}catch(Exception e){
			// the file is then closed when Fiji ends
		}
	}
}

/**
 * New in V0.2.1: closes the images Bio-Formats opened as virtual stacks only to count a file's series, with their readers.
 * Otherwise each one keeps its file open (on Windows locked) until Fiji ends, one per listed file.
 */
private static void closeReaders(ImagePlus [] imps){
	for(ImagePlus ip : imps){
		if(ip == null)	continue;
		try{
			if(ip.getStack() instanceof loci.plugins.util.BFVirtualStack) {
				((loci.plugins.util.BFVirtualStack) ip.getStack()).getReader().close();
			}
		}catch(Exception e){
			// the file is then closed when Fiji ends
		}
		ip.close();
	}
}

/**
 * New in V0.2.1: closes an image after its task (a work copy, or the input the task opened). An error here must not
 * end the batch, so it is logged; a cancelled macro or a stopped thread still ends the run.
 */
private static void closeAfterTask(ImagePlus imp){
	if(imp == null)	return;
	try{
		imp.changes = false;
		imp.close();
	}catch(Throwable e){
		rethrowIfRunEnds(e);
		IJ.log(PLUGIN_NAME + ": could not close " + imp.getTitle() + " after its task (" + e + ").");
	}
}

/** @return a newline-joined stack trace, as the error messages below all build by hand. */
private static String stackTraceToString(Throwable e){
	StringBuilder sb = new StringBuilder();
	for(StackTraceElement line : e.getStackTrace()){
		sb.append(" \n ").append(line.toString());
	}
	return sb.toString();
}

/**
 * Tells why the run stops before any image is processed: as a dialog, or in a macro or headless run, where
 * a dialog would hold up the batch or cannot open at all, in the Log.
 * 
 * New in V0.2.1
 */
private void stopMessage(String message){
	if(showGUIs && !GraphicsEnvironment.isHeadless())	new WaitForUserDialog(message).show();
	else	IJ.log(PLUGIN_NAME + ": " + message.replace("\n", " "));
}

private void stayAwake() {
	if(robo == null) return;
	java.awt.PointerInfo pointer = MouseInfo.getPointerInfo();	// New in V0.2.1: null without a pointer device
	if(pointer == null) return;
	robo.mouseMove(pointer.getLocation().x, pointer.getLocation().y);
}
}
