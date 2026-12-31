args => {
    if (!args || typeof args.input !== "string" || args.input.length > 4096) {
        throw new Error("Expected input text of at most 4096 UTF-16 code units");
    }
    let total = 0;
    let nonWhitespace = 0;
    for (const character of args.input) {
        total++;
        if (!/\s/u.test(character)) nonWhitespace++;
    }
    return `Code points: ${total}; Non-whitespace: ${nonWhitespace}`;
}
