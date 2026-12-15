#!/bin/bash
set -eu
mkdir -p deps/javacheck
javac -d deps/javacheck Route.java tests/PolicyTest.java
java -cp deps/javacheck org.aulama.lab.hdrprobe.PolicyTest
javac -d deps/javacheck ClockTrim.java tests/TrimTest.java
java -cp deps/javacheck org.aulama.lab.hdrprobe.TrimTest
javac -d deps/javacheck PlaybackBudget.java tests/BudgetTest.java
java -cp deps/javacheck org.aulama.lab.hdrprobe.BudgetTest
