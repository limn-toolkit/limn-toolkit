-- Writes down what VoiceOver says, as text: it asks VoiceOver for its last phrase every few tens of
-- milliseconds and appends each change to a file with the time, until a stop file exists.
--
-- It is the second way to read a VoiceOver run, beside photographing the caption panel (vocap). It
-- needs "Allow VoiceOver to be controlled with AppleScript" turned on in VoiceOver Utility, and the
-- process that runs it allowed to control VoiceOver; it needs no screen recording. What it cannot
-- see is a phrase VoiceOver replaces sooner than one turn of the loop, so two runs of the same steps
-- can differ by a phrase said in passing.
--
-- The stop file is looked at once in 25 turns: looking costs a process, and a phrase goes by in that
-- time.
--
-- usage: osascript voiceover-phrases.applescript <out.txt> <stop-file>
on run argv
	set outFile to item 1 of argv
	set stopFile to item 2 of argv
	set lastText to ""
	set n to 0
	repeat
		set n to n + 1
		if n mod 25 is 0 then
			try
				do shell script "test -e " & quoted form of stopFile
				exit repeat
			end try
		end if
		try
			with timeout of 2 seconds
				tell application "VoiceOver" to set t to content of last phrase
			end timeout
			if t is not missing value and t is not lastText then
				set lastText to t
				do shell script "/usr/bin/perl -MTime::HiRes=time -MPOSIX -e 'my $t=time; printf qq(%s.%03d %s\\n), strftime(q(%H:%M:%S), localtime($t)), ($t-int($t))*1000, $ARGV[0]' " & quoted form of t & " >> " & quoted form of outFile
			end if
		end try
		delay 0.02
	end repeat
end run
